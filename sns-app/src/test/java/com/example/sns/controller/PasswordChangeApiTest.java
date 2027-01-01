package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.example.messages.auth.AuthCookies;
import com.example.messages.auth.RsaKeys;
import com.example.messages.support.ConcurrentRequests;
import com.example.sns.config.AuthTokenIssuer;
import com.example.sns.entity.RefreshToken;
import com.example.sns.entity.User;
import com.example.sns.push.PushSocketHandler;
import com.example.sns.repository.LoginHistoryRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.RefreshTokenService;
import com.example.sns.support.FakeSocketSession;
import com.example.sns.support.LoginAttemptKeys;
import com.example.sns.support.TestUsers;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import jakarta.servlet.http.Cookie;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.HtmlUtils;

/** 비밀번호 변경. 커밋 뒤의 푸시와 이력까지 봐야 해서 DB를 따로 쓰고 끝나면 버린다 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:passwordchange;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@DirtiesContext
class PasswordChangeApiTest {

    private static final String IP = "203.0.113.10";
    private static final String OLD = "Test1234!";
    private static final String NEW = "Newpass12!";
    private static final String WRONG = "Wrong9876!";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenService refreshTokenService;

    @Autowired
    private LoginHistoryRepository loginHistoryRepository;

    @Autowired
    private PushSocketHandler socketHandler;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redis;

    @Value("${jwt.private-key}")
    private String privateKey;

    @BeforeEach
    @AfterEach
    void 비우기() {
        LoginAttemptKeys.clear(redis);
        loginHistoryRepository.deleteAll();
    }

    /** 로그인 한 번이 받은 쿠키 둘 */
    private record Device(Cookie access, Cookie refresh) {
    }

    @Test
    @DisplayName("변경하면 새 비밀번호로만 로그인된다")
    void 새_비밀번호로만_로그인된다() throws Exception {
        testUsers.create("changer");
        Device device = loggedIn("changer", OLD);

        assertThat(change(device, OLD, NEW).getStatus()).isEqualTo(200);

        assertThat(login("changer", OLD).getStatus()).isEqualTo(401);
        assertThat(login("changer", NEW).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("다른 기기의 토큰과 이 기기의 옛 쿠키는 모두 거절하고, 이 기기는 새 쿠키로 유지한다")
    void 옛_토큰은_모두_거절한다() throws Exception {
        testUsers.create("devices");
        Device here = loggedIn("devices", OLD);
        Device other = loggedIn("devices", OLD);

        MockHttpServletResponse changed = change(here, OLD, NEW);
        assertThat(changed.getStatus()).isEqualTo(200);
        Device renewed = device(changed);

        for (Cookie old : List.of(other.access(), other.refresh(), here.access(), here.refresh())) {
            assertThat(probe(old)).as(old.getName()).isEqualTo(401);
        }
        assertThat(probe(renewed.access())).isEqualTo(204);
        assertThat(probe(renewed.refresh())).isEqualTo(204);
    }

    @Test
    @DisplayName("변경 전에 읽은 회원으로 변경 뒤에 발급하거나, 변경 전에 읽은 토큰을 변경 뒤에 회전시켜도 무효다")
    void 늦게_저장된_옛_토큰도_거절한다() throws Exception {
        User user = testUsers.create("latecomer");
        User readBefore = userRepository.findById(user.getId()).orElseThrow();
        RefreshToken tokenBefore = refreshTokenService.findUsable(refreshTokenService.issue(readBefore)).orElseThrow();

        assertThat(change(loggedIn("latecomer", OLD), OLD, NEW).getStatus()).isEqualTo(200);

        assertThat(refreshTokenService.findUsable(refreshTokenService.issue(readBefore))).isEmpty();
        String rotated = refreshTokenService.rotate(tokenBefore).orElseThrow();
        assertThat(refreshTokenService.findUsable(rotated)).isEmpty();
    }

    @Test
    @DisplayName("tokenVersion 클레임이 없는 토큰은 비밀번호를 바꾼 적 없는 회원에게만 유효하다")
    void 클레임이_없는_토큰() throws Exception {
        User user = testUsers.create("legacy");
        Cookie legacy = legacyToken(user);
        assertThat(probe(legacy)).isEqualTo(204);

        assertThat(change(loggedIn("legacy", OLD), OLD, NEW).getStatus()).isEqualTo(200);

        assertThat(probe(legacy)).isEqualTo(401);
    }

    @Test
    @DisplayName("정지된 계정이라도 옛 토큰은 정지 안내(403)가 아니라 401")
    void 옛_토큰은_401() throws Exception {
        User user = testUsers.create("banned");
        Device old = loggedIn("banned", OLD);
        Device renewed = device(change(old, OLD, NEW));
        jdbcTemplate.update("update user set suspended_until = ? where id = ?",
                LocalDateTime.now().plusDays(1), user.getId());

        assertThat(probe(renewed.access())).isEqualTo(403);
        assertThat(probe(old.access())).isEqualTo(401);
        assertThat(probe(old.refresh())).isEqualTo(401);
    }

    @Test
    @DisplayName("변경 실패와 로그인 실패는 합쳐 세어 5번 뒤에는 둘 다 429이고, 이력은 로그인과 같게 남긴다")
    void 시도_제한을_로그인과_나눠_쓴다() throws Exception {
        User user = testUsers.create("counted");
        Device device = loggedIn("counted", OLD);
        loginHistoryRepository.deleteAll();

        for (int i = 0; i < 3; i++) {
            MockHttpServletResponse wrong = change(device, WRONG, NEW);
            assertThat(wrong.getStatus()).isEqualTo(400);
            assertThat(ConcurrentRequests.body(wrong)).contains("\"field\":\"currentPassword\"");
        }
        assertThat(login("counted", WRONG).getStatus()).isEqualTo(401);
        assertThat(login("COUNTED", WRONG).getStatus()).isEqualTo(401);

        MockHttpServletResponse blocked = change(device, OLD, NEW);
        assertThat(blocked.getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(blocked.getHeader("Retry-After"))).isBetween(590L, 600L);
        assertThat(ConcurrentRequests.body(blocked)).contains("시도가 많습니다. 10분 뒤에 다시 시도해 주세요.");
        assertThat(login("counted", OLD).getStatus()).isEqualTo(429);

        assertThat(jdbcTemplate.queryForList(
                "select result from login_history where user_id = ? order by id", String.class, user.getId()))
                .containsExactly("WRONG_PASSWORD", "WRONG_PASSWORD", "WRONG_PASSWORD", "WRONG_PASSWORD",
                        "WRONG_PASSWORD", "BLOCKED_ACCOUNT");
    }

    @Test
    @DisplayName("막힌 뒤 첫 시도가 변경이면 그때 차단 이력을 남기고, 변경 성공은 남기지 않는다")
    void 변경에서_처음_막혀도_이력에_남는다() throws Exception {
        testUsers.create("first");
        Device device = loggedIn("first", OLD);
        loginHistoryRepository.deleteAll();

        for (int i = 0; i < 5; i++) {
            change(device, WRONG, NEW);
        }
        change(device, OLD, NEW);
        change(device, OLD, NEW);

        assertThat(jdbcTemplate.queryForList("select result from login_history where result like 'BLOCKED%'",
                String.class)).containsExactly("BLOCKED_ACCOUNT");

        LoginAttemptKeys.clear(redis);
        loginHistoryRepository.deleteAll();
        assertThat(change(device, OLD, NEW).getStatus()).isEqualTo(200);
        assertThat(loginHistoryRepository.count()).isZero();
    }

    @Test
    @DisplayName("규칙에 맞지 않거나, 없거나, 현재와 같은 새 비밀번호는 400이고 비밀번호가 바뀌지 않는다")
    void 새_비밀번호_검증() throws Exception {
        testUsers.create("strict");
        Device device = loggedIn("strict", OLD);

        for (String body : List.of(
                body(OLD, "short1!"), body(OLD, "nouppercase1!"), body(OLD, "Abcdefgh1234!@#$"), body(OLD, ""),
                body(OLD, OLD), "{\"currentPassword\":\"" + OLD + "\"}")) {
            MockHttpServletResponse response = send(device, body);
            assertThat(response.getStatus()).as(body).isEqualTo(400);
            assertThat(ConcurrentRequests.body(response)).as(body).contains("\"field\":\"newPassword\"");
        }
        MockHttpServletResponse noCurrent = send(device, "{\"newPassword\":\"" + NEW + "\"}");
        assertThat(noCurrent.getStatus()).isEqualTo(400);
        assertThat(ConcurrentRequests.body(noCurrent)).contains("\"field\":\"currentPassword\"");

        assertThat(login("strict", OLD).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("로그인하지 않으면 API는 401이고 화면은 홈으로 보낸다")
    void 비로그인() throws Exception {
        assertThat(mockMvc.perform(put("/api/users/password").contentType("application/json").content(body(OLD, NEW)))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mockMvc.perform(get("/password")).andReturn().getResponse().getRedirectedUrl()).isEqualTo("/");
    }

    @Test
    @DisplayName("변경하면 그 회원의 소켓은 모두 닫고 다른 회원의 소켓은 그대로 둔다")
    void 소켓을_닫는다() throws Exception {
        User user = testUsers.create("sockets");
        User bystander = testUsers.create("bystander");
        FakeSocketSession first = FakeSocketSession.connect(socketHandler, user.getId());
        FakeSocketSession second = FakeSocketSession.connect(socketHandler, user.getId());
        FakeSocketSession other = FakeSocketSession.connect(socketHandler, bystander.getId());

        assertThat(change(loggedIn("sockets", OLD), OLD, NEW).getStatus()).isEqualTo(200);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(first.closed()).isTrue();
            assertThat(second.closed()).isTrue();
        });
        assertThat(other.closed()).isFalse();
    }

    @Test
    @DisplayName("변경 화면은 가입 화면과 같은 비밀번호 조건을 보이고, 헤더 메뉴에서 회원탈퇴 위에 링크가 있다")
    void 화면() throws Exception {
        testUsers.create("viewer");
        Device device = loggedIn("viewer", OLD);

        String page = mockMvc.perform(get("/password").cookie(device.access()))
                .andReturn().getResponse().getContentAsString();
        List<String> signup = new ObjectMapper().readTree(mockMvc.perform(get("/api/users/signup-rules"))
                        .andReturn().getResponse().getContentAsString())
                .path("passwordConditions").findValuesAsText("regex");

        assertThat(conditions(page)).hasSize(5).isEqualTo(signup);
        assertThat(page).contains("id=\"currentPassword\"", "autocomplete=\"current-password\"",
                "id=\"newPassword\"", "id=\"newPasswordConfirm\"");
        assertThat(page.indexOf("href=\"/password\"")).isPositive().isLessThan(page.indexOf("id=\"deleteAccountBtn\""));
    }

    private static List<String> conditions(String html) {
        return Pattern.compile("data-regex=\"([^\"]*)\"").matcher(html.substring(html.indexOf("password-rules")))
                .results().map(result -> HtmlUtils.htmlUnescape(result.group(1))).toList();
    }

    private Cookie legacyToken(User user) throws GeneralSecurityException {
        return new Cookie(AuthCookies.ACCESS, Jwts.builder()
                .subject(user.getUsername())
                .claim("userId", user.getId())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(RsaKeys.privateKey(privateKey, "jwt.private-key"), Jwts.SIG.RS256)
                .compact());
    }

    /** 쿠키 하나만 보내 인증되면 204, 아니면 401(정지는 403) */
    private int probe(Cookie cookie) throws Exception {
        return mockMvc.perform(post("/api/auth/refresh").cookie(cookie)).andReturn().getResponse().getStatus();
    }

    private MockHttpServletResponse login(String username, String password) throws Exception {
        return mockMvc.perform(post("/api/users/login")
                .contentType("application/json")
                .header("X-Forwarded-For", IP)
                .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andReturn().getResponse();
    }

    private Device loggedIn(String username, String password) throws Exception {
        return device(login(username, password));
    }

    private static Device device(MockHttpServletResponse response) {
        Map<String, Cookie> cookies = Map.of(
                AuthCookies.ACCESS, response.getCookie(AuthCookies.ACCESS),
                AuthTokenIssuer.REFRESH_COOKIE, response.getCookie(AuthTokenIssuer.REFRESH_COOKIE));
        return new Device(cookies.get(AuthCookies.ACCESS), cookies.get(AuthTokenIssuer.REFRESH_COOKIE));
    }

    private static String body(String current, String next) {
        return "{\"currentPassword\":\"" + current + "\",\"newPassword\":\"" + next + "\"}";
    }

    private MockHttpServletResponse change(Device device, String current, String next) throws Exception {
        return send(device, body(current, next));
    }

    private MockHttpServletResponse send(Device device, String body) throws Exception {
        return mockMvc.perform(put("/api/users/password")
                .cookie(device.access())
                .header("X-Forwarded-For", IP)
                .contentType("application/json")
                .content(body))
                .andReturn().getResponse();
    }
}
