package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.example.messages.support.ConcurrentRequests;
import com.example.messages.support.MySqlTestContainer;
import com.example.sns.config.AuthTokenIssuer;
import com.example.sns.entity.User;
import com.example.sns.support.LoginAttemptKeys;
import com.example.sns.support.TestUsers;
import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;

/** 비밀번호 변경과 겹치는 요청. 행 잠금과 격리 수준이 H2와 달라 MySQL에서 돌린다 */
@SpringBootTest
@AutoConfigureMockMvc
class PasswordChangeConcurrencyMySqlTest {

    private static final GenericContainer<?> MYSQL = MySqlTestContainer.create("sns_password", "pwtest", "pw-test");
    private static final String OLD = "Test1234!";
    private static final int ROUNDS = 5;

    @DynamicPropertySource
    static void mysql(DynamicPropertyRegistry registry) {
        MySqlTestContainer.useAsDataSource(registry, MYSQL, "sns_password", "pwtest", "pw-test");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    @AfterEach
    void 비우기() {
        LoginAttemptKeys.clear(redis);
    }

    @Test
    @DisplayName("로그인, 갱신, 변경을 동시에 보내도 500이 없고, 끝난 뒤 옛 버전의 토큰은 모두 무효다")
    void 동시에_보내도_옛_토큰이_남지_않는다() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            User user = testUsers.create("race" + round);
            Cookie access = testUsers.cookie(user);
            List<Cookie> refreshes = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                refreshes.add(cookie(send(loginRequest(user, OLD, 100 + i)), AuthTokenIssuer.REFRESH_COOKIE));
            }
            // 변경 뒤에는 무효여야 하는 토큰. 동시에 보낸 로그인과 갱신이 받아 간 것을 모은다
            List<Cookie> oldTokens = new CopyOnWriteArrayList<>(refreshes);
            oldTokens.add(access);

            Map<String, Long> responses = ConcurrentRequests.send(mockMvc, 11, i -> {
                if (i == 0) {
                    return changeRequest(access, "Newpass12!");
                }
                if (i <= 5) {
                    return loginRequest(user, OLD, i);
                }
                return post("/api/auth/refresh").cookie(refreshes.get(i - 6));
            }, response -> {
                String body = ConcurrentRequests.body(response);
                if (!body.contains("변경했습니다")) {
                    Arrays.stream(response.getCookies()).forEach(oldTokens::add);
                }
                return String.valueOf(response.getStatus());
            });

            assertThat(responses.keySet()).as("round %d %s", round, responses).isSubsetOf("200", "204", "401");
            for (Cookie old : oldTokens) {
                assertThat(send(post("/api/auth/refresh").cookie(old)).getStatus())
                        .as("round %d %s", round, old.getName()).isEqualTo(401);
            }
        }
    }

    @Test
    @DisplayName("동시에 두 번 변경하면 하나만 성공한다")
    void 동시에_두_번_변경() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            User user = testUsers.create("twice" + round);
            Cookie access = testUsers.cookie(user);

            Map<String, Long> responses = ConcurrentRequests.send(mockMvc, 2,
                    i -> changeRequest(access, "Newpass1" + i + "!"),
                    response -> String.valueOf(response.getStatus()));

            // 늦은 쪽은 요청이 겹친 정도에 따라 인증 실패(401), 틀린 비밀번호(400), 저장 충돌(409) 중 하나다
            assertThat(responses.get("200")).as("round %d %s", round, responses).isEqualTo(1);
            assertThat(responses.keySet()).isSubsetOf("200", "400", "401", "409");
        }
    }

    private MockHttpServletRequestBuilder loginRequest(User user, String password, int client) {
        // 시도 제한은 확인 전에 세므로, 같은 IP로 동시에 보내면 정상 요청도 막힌다
        return post("/api/users/login")
                .contentType("application/json")
                .header("X-Forwarded-For", "198.51.100." + client)
                .content("{\"username\":\"" + user.getUsername() + "\",\"password\":\"" + password + "\"}");
    }

    private MockHttpServletRequestBuilder changeRequest(Cookie access, String next) {
        return put("/api/users/password")
                .cookie(access)
                .contentType("application/json")
                .content("{\"currentPassword\":\"" + OLD + "\",\"newPassword\":\"" + next + "\"}");
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private static Cookie cookie(MockHttpServletResponse response, String name) {
        Cookie cookie = response.getCookie(name);
        assertThat(cookie).as(name + " " + response.getStatus()).isNotNull();
        return cookie;
    }
}
