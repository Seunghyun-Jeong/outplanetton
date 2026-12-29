package com.example.sns.service;

import com.example.sns.entity.LoginHistory;
import com.example.sns.util.Sha256;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

/**
 * 로그인 시도 제한. 서버 여러 대가 함께 세도록 Redis에 두고, 확인과 증가는 Lua 스크립트 하나로 처리해
 * 동시 요청이 한도를 넘지 못하게 한다.
 *
 * (IP + 계정)과 IP 전체를 센다. 계정 전체는 세지 않는다. 아이디가 공개된 닉네임이라 남이 계정을 잠글 수 있다.
 *
 * Redis가 멈추면 로그인을 허용한다. 제한 때문에 아무도 로그인하지 못하는 쪽이 더 큰 장애다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoginAttemptLimiter {

    private static final int ACCOUNT_LIMIT = 5;
    private static final int IP_LIMIT = 50;
    private static final Duration WINDOW = Duration.ofMinutes(10);

    // KEYS: IP, (IP + 계정). ARGV: 두 키의 한도, 만료(ms). 반환: {걸린 키의 순번(없으면 0), 남은 ms, 첫 차단이면 1}
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> START = new DefaultRedisScript<>("""
            for i, key in ipairs(KEYS) do
              if tonumber(redis.call('HGET', key, 'count') or 0) >= tonumber(ARGV[i]) then
                return {i, redis.call('PTTL', key), redis.call('HSETNX', key, 'logged', 1)}
              end
            end
            for _, key in ipairs(KEYS) do
              redis.call('HINCRBY', key, 'count', 1)
              redis.call('PEXPIRE', key, ARGV[3], 'NX')
            end
            return {0, 0, 0}
            """, List.class);

    // 이 일을 START에서 하면, 성공할 시도가 한도 자리를 잠깐 차지했다 빠져도 만료가 늘어 옛 실패가 계속 남는다
    private static final RedisScript<Void> FAIL = new DefaultRedisScript<>("""
            for i, key in ipairs(KEYS) do
              if tonumber(redis.call('HGET', key, 'count') or 0) >= tonumber(ARGV[i]) then
                redis.call('PEXPIRE', key, ARGV[3])
              end
            end
            """, Void.class);

    // IP 키는 지우지 않는다. 지우면 공격자가 자기 계정으로 로그인해 IP 횟수를 초기화할 수 있다.
    // 그사이 만료된 키를 빼면 만료 없는 -1 키가 생기므로 있을 때만 뺀다
    private static final RedisScript<Void> SUCCEED = new DefaultRedisScript<>("""
            redis.call('DEL', KEYS[2])
            if redis.call('EXISTS', KEYS[1]) == 1 then
              redis.call('HINCRBY', KEYS[1], 'count', -1)
              redis.call('HDEL', KEYS[1], 'logged')
            end
            """, Void.class);

    private final StringRedisTemplate redis;

    /**
     * 로그인 시도 한 번.
     *
     * @param keys              세어 둔 Redis 키. Redis가 멈춰 세지 못했거나 막혔으면 비어 있다
     * @param blockedBy         막혔으면 어느 한도인지, 아니면 null
     * @param retryAfterSeconds 막혔을 때 풀리기까지 남은 시간
     * @param firstBlock        막힌 뒤 첫 시도인지
     */
    public record Attempt(List<String> keys, LoginHistory.Result blockedBy, long retryAfterSeconds,
                          boolean firstBlock) {

        private static final Attempt UNCOUNTED = new Attempt(List.of(), null, 0, false);

        public boolean blocked() {
            return blockedBy != null;
        }
    }

    /**
     * 비밀번호를 확인하기 전에 부른다. 확인한 뒤에 세면 동시 요청이 모두 확인을 통과한다.
     *
     * @param username 표기를 통일한 아이디. 없는 아이디도 같은 기준으로 세야 막히는 시점이 같다
     */
    public Attempt start(String username, String ip) {
        String source = countingUnit(ip);
        // 해시로 두는 이유: 아이디 입력란에 비밀번호를 넣는 사람이 있다
        List<String> keys = List.of("login-attempt:ip:" + source,
                "login-attempt:pair:" + source + ":" + Sha256.hex(username));
        try {
            List<?> result = run(START, keys);
            int limited = ((Long) result.get(0)).intValue();
            if (limited == 0) {
                return new Attempt(keys, null, 0, false);
            }
            return new Attempt(List.of(),
                    limited == 1 ? LoginHistory.Result.BLOCKED_IP : LoginHistory.Result.BLOCKED_ACCOUNT,
                    Math.ceilDiv((Long) result.get(1), 1000L),
                    (Long) result.get(2) == 1);
        } catch (DataAccessException e) {
            warn(e);
            return Attempt.UNCOUNTED;
        }
    }

    // 회선 하나가 보통 IPv6 /64를 통째로 받아, 주소 전체로 세면 주소를 바꿔 가며 제한을 피할 수 있다
    private static String countingUnit(String ip) {
        // ':'가 있는 문자열은 DNS를 조회하지 않고 IPv6 표기로만 해석한다
        if (!ip.contains(":")) {
            return ip;
        }
        try {
            InetAddress address = InetAddress.getByName(ip);
            // IPv4-mapped 표기(::ffff:1.2.3.4)는 IPv4 주소로 해석된다. 앞 64비트로 묶으면 모든 IPv4가 하나가 된다
            if (address instanceof Inet4Address) {
                return address.getHostAddress();
            }
            return HexFormat.of().formatHex(address.getAddress(), 0, 8) + "/64";
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("IP 주소 형식이 아닙니다", e);
        }
    }

    /** 횟수는 start에서 이미 늘렸다. 한도에 이른 키만 지금부터 다시 10분 막는다 */
    public void fail(Attempt attempt) {
        finish(FAIL, attempt);
    }

    public void succeed(Attempt attempt) {
        finish(SUCCEED, attempt);
    }

    private void finish(RedisScript<Void> script, Attempt attempt) {
        // 세지 못한 시도는 Redis를 다시 부르지 않는다. 부르면 로그인 한 번이 명령 대기(1초)를 두 번 기다린다
        if (attempt.keys().isEmpty()) {
            return;
        }
        try {
            run(script, attempt.keys());
        } catch (DataAccessException e) {
            warn(e);
        }
    }

    private <T> T run(RedisScript<T> script, List<String> keys) {
        return redis.execute(script, keys, String.valueOf(IP_LIMIT), String.valueOf(ACCOUNT_LIMIT),
                String.valueOf(WINDOW.toMillis()));
    }

    private void warn(DataAccessException e) {
        // 앱 로그는 마스킹 없이 수집되고 예외 메시지에는 키(IP)가 들어갈 수 있어 예외 종류만 남긴다
        log.warn("로그인 시도 제한을 적용하지 못함: {}", e.getClass().getSimpleName());
    }
}
