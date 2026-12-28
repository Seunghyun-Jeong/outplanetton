package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ch.qos.logback.classic.Level;
import com.example.messages.logging.LogCapture;
import com.example.sns.support.TestUsers;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 로그인 시도 횟수를 두는 Redis가 멈췄을 때 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class LoginAttemptFallbackTest {

    private static final String IP = "203.0.113.7";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestUsers testUsers;

    @MockitoBean
    private StringRedisTemplate redis;

    @BeforeEach
    void Redis를_멈춘다() {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new RedisConnectionFailureException("secret-detail"));
    }

    @Test
    @DisplayName("로그인은 허용하고 예외 종류만 WARN으로 남기며, 로그인 한 번에 Redis는 한 번만 부른다")
    void 로그인은_허용한다() throws Exception {
        testUsers.create("outage");

        for (String[] attempt : new String[][]{{"Test1234!", "200"}, {"Wrong9876!", "401"}}) {
            clearInvocations(redis);
            try (LogCapture logs = LogCapture.capture()) {
                int status = mockMvc.perform(post("/api/users/login")
                                .contentType("application/json")
                                .header("X-Forwarded-For", IP)
                                .content("{\"username\":\"outage\",\"password\":\"" + attempt[0] + "\"}"))
                        .andReturn().getResponse().getStatus();

                assertThat(String.valueOf(status)).isEqualTo(attempt[1]);
                assertThat(mockingDetails(redis).getInvocations()).hasSize(1);
                assertThat(logs.containing("RedisConnectionFailureException"))
                        .singleElement()
                        .satisfies(event -> {
                            assertThat(event.getLevel()).isEqualTo(Level.WARN);
                            assertThat(event.getThrowableProxy()).isNull();
                        });
                for (String secret : List.of(IP, "outage", "secret-detail")) {
                    assertThat(logs.containing(secret)).isEmpty();
                }
            }
        }
    }
}
