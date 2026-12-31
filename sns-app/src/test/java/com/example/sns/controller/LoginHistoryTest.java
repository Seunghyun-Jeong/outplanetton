package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ch.qos.logback.classic.Level;
import com.example.messages.logging.LogCapture;
import com.example.sns.entity.LoginHistory;
import com.example.sns.entity.User;
import com.example.sns.repository.LoginHistoryRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.LoginHistoryService;
import com.example.sns.service.UserService;
import com.example.sns.support.LoginAttemptKeys;
import com.example.sns.support.TestUsers;
import com.example.sns.support.TestWithdrawals;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 로그인 이력. 요청 ID는 실제 Tomcat에서만 붙으므로 RequestIdTest가 확인한다.
 * 이력이 로그인과 따로 커밋되는 것까지 보려고 테스트를 트랜잭션으로 감싸지 않고, DB를 따로 쓰고 끝나면 버린다.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:loginhistory;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@DirtiesContext
class LoginHistoryTest {

    @Autowired
    private TestWithdrawals testWithdrawals;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserService userService;

    @Autowired
    private LoginHistoryService loginHistoryService;

    @MockitoSpyBean
    private LoginHistoryRepository loginHistoryRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    void 이력_비우기() {
        loginHistoryRepository.deleteAll();
        LoginAttemptKeys.clear(redis);
    }

    @Test
    @DisplayName("성공, 비밀번호 틀림, 없는 아이디, 정지 계정이 구분되어 남는다")
    void 결과별로_한_행씩_남는다() throws Exception {
        User user = testUsers.create("history");
        User suspended = testUsers.create("banned");
        suspended.setSuspendedUntil(LocalDateTime.now().plusDays(1));
        userRepository.save(suspended);

        assertThat(login("history", "Test1234!").getStatus()).isEqualTo(200);
        assertThat(login("history", "Wrong9876!").getStatus()).isEqualTo(401);
        assertThat(login("nobody", "Test1234!").getStatus()).isEqualTo(401);
        assertThat(login("banned", "Test1234!").getStatus()).isEqualTo(403);

        assertThat(rows()).extracting(row -> row.get("result"), row -> row.get("user_id"), row -> row.get("ip"))
                .containsExactly(
                        tuple("SUCCESS", user.getId(), "127.0.0.1"),
                        tuple("WRONG_PASSWORD", user.getId(), "127.0.0.1"),
                        tuple("UNKNOWN_USERNAME", null, "127.0.0.1"),
                        tuple("SUSPENDED", suspended.getId(), "127.0.0.1"));
    }

    @Test
    @DisplayName("입력한 아이디와 비밀번호, 발급한 토큰은 어느 컬럼에도 남지 않는다")
    void 입력값과_토큰은_남지_않는다() throws Exception {
        testUsers.create("careful");

        // 아이디 칸에 비밀번호를 잘못 넣은 경우
        login("Oops1234!", "Other9876!");
        login("careful", "Wrong9876!");
        MockHttpServletResponse succeeded = login("careful", "Test1234!");

        List<String> secrets = new ArrayList<>(List.of("Oops1234!", "Other9876!", "Wrong9876!", "Test1234!", "careful"));
        secrets.add(succeeded.getCookie("JWT_TOKEN").getValue());
        secrets.add(succeeded.getCookie("REFRESH_TOKEN").getValue());
        assertThat(rows()).hasSize(3).allSatisfy(row -> secrets.forEach(secret ->
                assertThat(row.values().toString()).doesNotContain(secret)));
    }

    @Test
    @DisplayName("믿지 않는 상대가 꾸며 보낸 X-Forwarded-For는 남지 않는다")
    void 꾸민_헤더는_무시한다() throws Exception {
        testUsers.create("spoofed");

        mockMvc.perform(loginRequest("spoofed", "Test1234!")
                .header("X-Forwarded-For", "203.0.113.7")
                .with(request -> {
                    request.setRemoteAddr("192.168.0.9");
                    return request;
                }));
        mockMvc.perform(loginRequest("spoofed", "Test1234!")
                .header("X-Forwarded-For", "1.1.1.1, 203.0.113.7"));

        assertThat(rows()).extracting(row -> row.get("ip")).containsExactly("192.168.0.9", "203.0.113.7");
    }

    @Test
    @DisplayName("이력 저장이 실패해도 로그인되고, 경고 로그에는 IP와 아이디, 예외 메시지가 없다")
    void 저장이_실패해도_로그인은_된다() throws Exception {
        testUsers.create("unlucky");
        doThrow(new DataIntegrityViolationException("secret-detail"))
                .when(loginHistoryRepository).save(any(LoginHistory.class));

        try (LogCapture logs = LogCapture.capture()) {
            MockHttpServletResponse response = mockMvc.perform(loginRequest("unlucky", "Test1234!")
                    .header("X-Forwarded-For", "203.0.113.7")).andReturn().getResponse();

            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.getCookie("JWT_TOKEN").getValue()).isNotBlank();
            assertThat(response.getCookie("REFRESH_TOKEN").getValue()).isNotBlank();
            assertThat(logs.containing("DataIntegrityViolationException"))
                    .singleElement()
                    .satisfies(event -> {
                        assertThat(event.getLevel()).isEqualTo(Level.WARN);
                        assertThat(event.getThrowableProxy()).isNull();
                    });
            for (String secret : List.of("203.0.113.7", "unlucky", "secret-detail")) {
                assertThat(logs.containing(secret)).isEmpty();
            }
        }
    }

    @Test
    @DisplayName("회원이 탈퇴해도 이력은 남는다")
    void 탈퇴해도_이력은_남는다() throws Exception {
        User user = testUsers.create("leaver");
        login("leaver", "Test1234!");

        testWithdrawals.withdrawAndPurge(user);

        assertThat(userRepository.findById(user.getId())).isEmpty();
        assertThat(rows()).extracting(row -> row.get("user_id")).containsExactly(user.getId());
    }

    @Test
    @DisplayName("90일이 지난 이력만 지운다")
    void 지난_이력만_지운다() {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(90);
        save(cutoff.minusMinutes(1), "192.0.2.1");
        save(cutoff.plusMinutes(1), "192.0.2.2");
        save(LocalDateTime.now(), "192.0.2.3");

        loginHistoryService.cleanUp();

        assertThat(rows()).extracting(row -> row.get("ip")).containsExactly("192.0.2.2", "192.0.2.3");
    }

    private void save(LocalDateTime createdAt, String ip) {
        loginHistoryRepository.save(
                new LoginHistory(null, LoginHistory.Result.UNKNOWN_USERNAME, ip, null, createdAt));
    }

    private List<Map<String, Object>> rows() {
        return jdbcTemplate.queryForList("select * from login_history order by id");
    }

    private MockHttpServletResponse login(String username, String password) throws Exception {
        return mockMvc.perform(loginRequest(username, password)).andReturn().getResponse();
    }

    private MockHttpServletRequestBuilder loginRequest(String username, String password) {
        return post("/api/users/login")
                .contentType("application/json")
                .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}");
    }
}
