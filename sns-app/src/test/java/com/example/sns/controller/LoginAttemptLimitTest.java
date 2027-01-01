package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.messages.logging.RequestId;
import com.example.messages.support.ConcurrentRequests;
import com.example.sns.entity.User;
import com.example.sns.repository.LoginHistoryRepository;
import com.example.sns.support.LoginAttemptKeys;
import com.example.sns.support.TestUsers;
import com.example.sns.util.Sha256;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 로그인 시도 제한. 이력이 로그인과 따로 커밋되므로 DB를 따로 쓰고 끝나면 버린다 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:loginlimit;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@DirtiesContext
class LoginAttemptLimitTest {

    private static final String IP = "203.0.113.1";
    private static final String OTHER_IP = "203.0.113.2";
    private static final String RIGHT = "Test1234!";
    private static final String WRONG = "Wrong9876!";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private LoginHistoryRepository loginHistoryRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redis;

    @MockitoSpyBean
    private PasswordEncoder passwordEncoder;

    @BeforeEach
    @AfterEach
    void 비우기() {
        LoginAttemptKeys.clear(redis);
        loginHistoryRepository.deleteAll();
    }

    @Test
    @DisplayName("5번 틀릴 때까지는 401이고 6번째는 비밀번호가 맞아도 429다")
    void 한도를_넘으면_막힌다() throws Exception {
        testUsers.create("limited");

        fail("limited", IP, 5);
        MockHttpServletResponse blocked = login("limited", RIGHT, IP);

        assertThat(blocked.getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(blocked.getHeader("Retry-After"))).isBetween(590L, 600L);
        assertThat(ConcurrentRequests.body(blocked))
                .contains("시도가 많습니다. 10분 뒤에 다시 시도해 주세요.");
        assertThat(blocked.getCookie("JWT_TOKEN")).isNull();
    }

    @Test
    @DisplayName("한도에 이르면 만료가 다시 10분이 되고, 막힌 동안 재시도해도 늘지 않으며, 만료되면 로그인된다")
    void 시간이_지나면_풀린다() throws Exception {
        testUsers.create("expiring");
        String ipKey = "login-attempt:ip:" + IP;
        String pairKey = "login-attempt:pair:" + IP + ":" + Sha256.hex("expiring");

        fail("expiring", IP, 4);
        shorten(ipKey, Duration.ofSeconds(60));
        shorten(pairKey, Duration.ofSeconds(60));
        fail("expiring", IP, 1);

        assertThat(redis.getExpire(pairKey)).isGreaterThan(590);
        assertThat(redis.getExpire(ipKey)).isBetween(1L, 60L);

        shorten(pairKey, Duration.ofSeconds(60));
        assertThat(login("expiring", WRONG, IP).getStatus()).isEqualTo(429);
        assertThat(redis.getExpire(pairKey)).isBetween(1L, 60L);

        shorten(pairKey, Duration.ofMillis(100));
        Thread.sleep(300);
        assertThat(login("expiring", RIGHT, IP).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("한 IP에서 막혀도 다른 IP의 같은 계정과 같은 IP의 다른 계정은 로그인된다")
    void 다른_IP와_다른_계정은_영향이_없다() throws Exception {
        testUsers.create("target");
        testUsers.create("neighbor");

        fail("target", IP, 5);

        assertThat(login("target", RIGHT, IP).getStatus()).isEqualTo(429);
        assertThat(login("target", RIGHT, OTHER_IP).getStatus()).isEqualTo(200);
        assertThat(login("neighbor", RIGHT, IP).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("한 IP에서 아이디를 바꿔 가며 50번 실패하면 그 IP는 어떤 계정이든 막힌다")
    void IP_한도() throws Exception {
        testUsers.create("bystander");

        for (int i = 0; i < 50; i++) {
            assertThat(login("guess" + i, WRONG, IP).getStatus()).isEqualTo(401);
        }

        assertThat(login("bystander", RIGHT, IP).getStatus()).isEqualTo(429);
        assertThat(login("guess50", WRONG, IP).getStatus()).isEqualTo(429);
        assertThat(login("bystander", RIGHT, OTHER_IP).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("IPv6는 같은 /64의 다른 주소로 바꿔도 막히고, 이력에는 주소 전체가 남는다")
    void IPv6는_64비트_단위로_막는다() throws Exception {
        testUsers.create("subnet");

        fail("subnet", "2001:db8:0:1::1", 5);

        assertThat(login("subnet", RIGHT, "2001:db8:0:1::2").getStatus()).isEqualTo(429);
        assertThat(blockedRows()).extracting(row -> row.get("ip")).containsExactly("2001:db8:0:1::2");
        assertThat(login("subnet", RIGHT, "2001:db8:0:2::1").getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("성공하면 계정 횟수는 지워지고 IP 횟수는 실패한 만큼 남는다")
    void 성공하면_계정_횟수만_지운다() throws Exception {
        testUsers.create("forgetful");

        fail("forgetful", IP, 4);
        assertThat(login("forgetful", RIGHT, IP).getStatus()).isEqualTo(200);
        fail("forgetful", IP, 4);
        assertThat(login("forgetful", RIGHT, IP).getStatus()).isEqualTo(200);

        assertThat(redis.opsForHash().get("login-attempt:ip:" + IP, "count")).isEqualTo("8");
    }

    @Test
    @DisplayName("틀린 비밀번호를 동시에 20번 보내도 5번만 확인한다")
    void 동시에_보내도_한도를_넘지_않는다() throws Exception {
        testUsers.create("parallel");

        Map<String, Long> responses = ConcurrentRequests.send(mockMvc, 20,
                i -> loginRequest("parallel", WRONG, IP),
                response -> String.valueOf(response.getStatus()));

        assertThat(responses).containsExactly(Map.entry("401", 5L), Map.entry("429", 15L));
    }

    @Test
    @DisplayName("막힌 시도는 어느 한도인지 구분해 막힌 뒤 첫 번째만 남기고, 풀린 뒤 다시 막히면 다시 남긴다")
    void 막힌_시도도_이력에_남는다() throws Exception {
        User user = testUsers.create("recorded");

        fail("recorded", IP, 5);
        for (int i = 0; i < 3; i++) {
            login("recorded", WRONG, IP);
        }
        assertThat(blockedRows()).extracting(row -> row.get("result"), row -> row.get("user_id"), row -> row.get("ip"))
                .containsExactly(tuple("BLOCKED_ACCOUNT", user.getId(), IP));

        LoginAttemptKeys.clear(redis);
        fail("recorded", IP, 5);
        login("recorded", WRONG, IP);
        login("recorded", WRONG, IP);
        assertThat(blockedRows()).hasSize(2);

        loginHistoryRepository.deleteAll();
        for (int i = 0; i < 50; i++) {
            login("guess" + i, WRONG, OTHER_IP);
        }
        login("nobody", WRONG, OTHER_IP);
        login("recorded", RIGHT, OTHER_IP);
        assertThat(blockedRows()).extracting(row -> row.get("result"), row -> row.get("user_id"))
                .containsExactly(tuple("BLOCKED_IP", null));
    }

    @Test
    @DisplayName("있는 아이디와 없는 아이디는 처음부터 막힌 뒤까지 응답이 같고, 둘 다 해시를 한 번씩 비교한다")
    void 아이디가_있는지_구분되지_않는다() throws Exception {
        testUsers.create("real");

        for (int i = 1; i <= 7; i++) {
            clearInvocations(passwordEncoder);
            MockHttpServletResponse existing = login("real", WRONG, IP);
            verify(passwordEncoder, times(i <= 5 ? 1 : 0)).matches(anyString(), anyString());

            clearInvocations(passwordEncoder);
            MockHttpServletResponse unknown = login("ghost", WRONG, OTHER_IP);
            verify(passwordEncoder, times(i <= 5 ? 1 : 0)).matches(anyString(), anyString());

            assertThat(describe(unknown)).isEqualTo(describe(existing));
        }
    }

    @Test
    @DisplayName("대소문자를 바꿔 가며 틀려도 있는 아이디와 없는 아이디가 똑같이 함께 세어져 막힌다")
    void 대소문자를_바꿔도_구분되지_않는다() throws Exception {
        testUsers.create("mixed");
        List<String> existing = List.of("mixed", "Mixed", "MIXED", "mIxed", "miXed", "mixEd");
        List<String> unknown = List.of("ghost", "Ghost", "GHOST", "gHost", "ghOst", "ghoSt");

        for (int i = 0; i < 6; i++) {
            MockHttpServletResponse first = login(existing.get(i), WRONG, IP);
            MockHttpServletResponse second = login(unknown.get(i), WRONG, OTHER_IP);

            assertThat(first.getStatus()).isEqualTo(i < 5 ? 401 : 429);
            assertThat(describe(second)).isEqualTo(describe(first));
        }
    }

    @Test
    @DisplayName("대문자로 입력해도 로그인되지만, 악센트가 붙은 표기는 다른 아이디로 본다")
    void 같은_아이디로_보는_범위() throws Exception {
        testUsers.create("accent");

        assertThat(login("Accent", RIGHT, IP).getStatus()).isEqualTo(200);
        assertThat(login("accént", RIGHT, IP).getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("아이디나 비밀번호가 없으면 아이디가 있든 없든 같은 400이다")
    void 빈_입력() throws Exception {
        testUsers.create("filled");

        for (String[] bodies : new String[][]{
                {"{\"username\":\"filled\"}", "{\"username\":\"ghost\"}"},
                {"{\"username\":\"filled\",\"password\":\" \"}", "{\"username\":\"ghost\",\"password\":\" \"}"},
                {"{\"password\":\"Test1234!\"}", "{\"username\":\"\",\"password\":\"Test1234!\"}"}}) {
            MockHttpServletResponse first = send(bodies[0]);
            MockHttpServletResponse second = send(bodies[1]);

            assertThat(first.getStatus()).isEqualTo(400);
            assertThat(ConcurrentRequests.body(first)).contains("아이디와 비밀번호를 모두 입력해주세요.");
            assertThat(describe(second)).isEqualTo(describe(first));
        }
    }

    @Test
    @DisplayName("Redis 키에 입력한 아이디가 그대로 들어가지 않는다")
    void 키에_아이디를_넣지_않는다() throws Exception {
        testUsers.create("careful");

        login("careful", WRONG, IP);
        // 아이디 입력란에 비밀번호를 넣은 경우
        login("Oops1234!", WRONG, IP);

        assertThat(LoginAttemptKeys.all(redis)).hasSize(3)
                .allSatisfy(key -> assertThat(key).doesNotContain("careful", "Oops1234!"));
    }

    private void shorten(String key, Duration ttl) {
        redis.expire(key, ttl.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void fail(String username, String ip, int times) throws Exception {
        for (int i = 0; i < times; i++) {
            assertThat(login(username, WRONG, ip).getStatus()).isEqualTo(401);
        }
    }

    private List<Map<String, Object>> blockedRows() {
        return jdbcTemplate.queryForList("select * from login_history where result like 'BLOCKED%' order by id");
    }

    private String describe(MockHttpServletResponse response) {
        Map<String, List<Object>> headers = new TreeMap<>();
        response.getHeaderNames().forEach(name -> headers.put(name, response.getHeaderValues(name)));
        // 요청마다 새로 만드는 값이라 비교에서 뺀다
        headers.remove(RequestId.HEADER);
        // 남은 시간은 두 요청을 보낸 시각에 따라 달라져 헤더가 있는지만 비교한다
        headers.computeIfPresent("Retry-After", (name, values) -> List.of("있음"));
        return response.getStatus() + " " + headers + " " + ConcurrentRequests.body(response);
    }

    private MockHttpServletResponse login(String username, String password, String ip) throws Exception {
        return mockMvc.perform(loginRequest(username, password, ip)).andReturn().getResponse();
    }

    private MockHttpServletRequestBuilder loginRequest(String username, String password, String ip) {
        return post("/api/users/login")
                .contentType("application/json")
                .header("X-Forwarded-For", ip)
                .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}");
    }

    private MockHttpServletResponse send(String body) throws Exception {
        return mockMvc.perform(post("/api/users/login").contentType("application/json").content(body))
                .andReturn().getResponse();
    }
}
