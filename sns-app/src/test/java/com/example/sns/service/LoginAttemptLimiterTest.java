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
                LoginAttemptLimiter.Attempt attempt = server.start(1L, "alice", IP);
                assertThat(attempt.blocked()).isFalse();
                server.fail(attempt);
            }

            assertThat(one.start(1L, "alice", IP).blockedBy()).isEqualTo(LoginHistory.Result.BLOCKED_ACCOUNT);
            assertThat(two.start(1L, "alice", IP).blockedBy()).isEqualTo(LoginHistory.Result.BLOCKED_ACCOUNT);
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
            for (long id = 1; id <= 80; id++) {
                long userId = id;
                tasks.add(() -> limiter.start(userId, "user" + userId, IP).blocked());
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
    @DisplayName("같은 회원이면 입력한 아이디 표기가 달라도 함께 센다")
    void 회원_id로_센다() {
        for (String typed : List.of("alice", "Alice", "ALICE", "alicé", "aLice")) {
            limiter.fail(limiter.start(1L, typed, IP));
        }

        assertThat(limiter.start(1L, "alice", IP).blocked()).isTrue();
    }

    @Test
    @DisplayName("성공을 알리기 전에 키가 만료됐으면 키를 새로 만들지 않는다")
    void 만료된_키는_빼지_않는다() {
        LoginAttemptLimiter.Attempt attempt = limiter.start(1L, "alice", IP);
        LoginAttemptKeys.clear(redis);

        limiter.succeed(attempt);

        assertThat(LoginAttemptKeys.all(redis)).isEmpty();
    }

    private LettuceConnectionFactory connect() {
        LettuceConnectionFactory factory = new LettuceConnectionFactory(host, port);
        factory.afterPropertiesSet();
        factory.start();
        return factory;
    }
}
