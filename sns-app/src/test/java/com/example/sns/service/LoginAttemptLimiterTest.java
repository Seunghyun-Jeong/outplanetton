package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.sns.entity.LoginHistory;
import com.example.sns.support.LoginAttemptKeys;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

@SpringBootTest
class LoginAttemptLimiterTest {

    private static final String IP = "203.0.113.9";

    @Autowired
    private LoginAttemptLimiter limiter;

    @Autowired
    private StringRedisTemplate redis;

    @Value("${spring.data.redis.host}")
    private String host;

    @Value("${spring.data.redis.port}")
    private int port;

    @BeforeEach
    @AfterEach
    void 비우기() {
        LoginAttemptKeys.clear(redis);
    }

    @Test
    @DisplayName("같은 Redis에 따로 연결한 서버 두 대의 횟수가 합쳐진다")
    void 서버_두_대() {
        LettuceConnectionFactory first = connect();
        LettuceConnectionFactory second = connect();
        try {
            LoginAttemptLimiter one = new LoginAttemptLimiter(new StringRedisTemplate(first));
            LoginAttemptLimiter two = new LoginAttemptLimiter(new StringRedisTemplate(second));

            for (int i = 0; i < 5; i++) {
                LoginAttemptLimiter server = i % 2 == 0 ? one : two;
                LoginAttemptLimiter.Attempt attempt = server.start("alice", IP);
                assertThat(attempt.blocked()).isFalse();
                server.fail(attempt);
            }

            assertThat(one.start("alice", IP).blockedBy()).isEqualTo(LoginHistory.Result.BLOCKED_ACCOUNT);
            assertThat(two.start("alice", IP).blockedBy()).isEqualTo(LoginHistory.Result.BLOCKED_ACCOUNT);
        } finally {
            first.destroy();
            second.destroy();
        }
    }

    @Test
    @DisplayName("계정이 모두 달라도 한 IP에서 동시에 80번 시도하면 50번만 통과한다")
    void IP_한도를_동시에_넘지_않는다() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(80);
        try {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (int i = 0; i < 80; i++) {
                String username = "user" + i;
                tasks.add(() -> limiter.start(username, IP).blocked());
            }
            List<Boolean> blocked = new ArrayList<>();
            for (Future<Boolean> future : executor.invokeAll(tasks)) {
                blocked.add(future.get());
            }

            assertThat(blocked).filteredOn(value -> !value).hasSize(50);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("성공을 알리기 전에 키가 만료됐으면 키를 새로 만들지 않는다")
    void 만료된_키는_빼지_않는다() {
        LoginAttemptLimiter.Attempt attempt = limiter.start("alice", IP);
        LoginAttemptKeys.clear(redis);

        limiter.succeed(attempt);

        assertThat(LoginAttemptKeys.all(redis)).isEmpty();
    }

    @Test
    @DisplayName("IPv6는 앞 64비트가 같으면 주소와 표기가 달라도 함께 세고, 다르면 따로 센다")
    void IPv6는_64비트_단위() {
        List<String> sameSubnet = List.of("2001:db8:0:1::1", "2001:db8:0:1:ffff:ffff:ffff:ffff",
                "2001:0db8:0000:0001:0000:0000:0000:0001", "2001:DB8:0:1::2", "2001:db8:0:1:1234::");
        sameSubnet.forEach(ip -> limiter.fail(limiter.start("alice", ip)));

        assertThat(limiter.start("alice", "2001:db8:0:1::99").blockedBy())
                .isEqualTo(LoginHistory.Result.BLOCKED_ACCOUNT);
        assertThat(limiter.start("alice", "2001:db8:0:2::1").blocked()).isFalse();
    }

    @Test
    @DisplayName("IPv6의 IP 한도도 앞 64비트 단위로 센다")
    void IPv6의_IP_한도() {
        for (int i = 0; i < 50; i++) {
            limiter.start("user" + i, "2001:db8:0:1::" + Integer.toHexString(i + 1));
        }

        assertThat(limiter.start("other", "2001:db8:0:1:abcd::1").blockedBy())
                .isEqualTo(LoginHistory.Result.BLOCKED_IP);
    }

    @Test
    @DisplayName("IPv4-mapped 주소는 IPv4 주소와 같이 세고, IPv4는 주소 전체로 센다")
    void IPv4_mapped() {
        for (int i = 0; i < 5; i++) {
            limiter.fail(limiter.start("alice", i % 2 == 0 ? IP : "::ffff:" + IP));
        }

        assertThat(limiter.start("alice", IP).blocked()).isTrue();
        assertThat(limiter.start("alice", "::ffff:" + IP).blocked()).isTrue();
        // 앞 64비트로 묶으면 모든 IPv4-mapped 주소가 하나가 된다
        assertThat(limiter.start("alice", "::ffff:203.0.113.10").blocked()).isFalse();
    }

    private LettuceConnectionFactory connect() {
        LettuceConnectionFactory factory = new LettuceConnectionFactory(host, port);
        factory.afterPropertiesSet();
        factory.start();
        return factory;
    }
}
