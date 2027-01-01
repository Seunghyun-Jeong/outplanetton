package com.example.sns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.auth.AuthCookies;
import com.example.messages.block.BlockTopic;
import com.example.messages.member.MemberTopic;
import com.example.messages.notification.NotificationTopic;
import com.example.messages.support.MySqlTestContainer;
import com.example.sns.dto.UserSignUpRequest;
import com.example.sns.entity.User;
import com.example.sns.push.PushSocketHandler;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.UserBlockService;
import com.example.sns.service.UserService;
import com.example.sns.support.AppProcess;
import com.example.sns.support.FakeSocketSession;
import com.example.sns.support.TestUsers;
import com.example.sns.support.TestWithdrawals;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;

/**
 * 본 앱(이 테스트의 컨텍스트)과 DM 앱(bootJar를 띄운 별도 프로세스)을 Kafka와 Redis로 이어 확인한다.
 * DM 앱에는 브라우저처럼 본 앱이 구운 쿠키로 직접 요청한다.
 *
 * DM 앱은 운영 설정 그대로 뜨고 MySQL에는 자기 스키마 권한만 있는 계정으로 붙는다.
 * 컨텍스트를 끝나고 버리는 이유는 NotificationSplitTest와 같다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:dmsplit;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1",
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "notification.outbox.relay.enabled=true"
})
@AutoConfigureMockMvc
@EmbeddedKafka(topics = {MemberTopic.NAME, MemberTopic.DLT, BlockTopic.NAME, BlockTopic.DLT, NotificationTopic.NAME},
        partitions = 3,
        brokerProperties = "auto.create.topics.enable=false")
@DirtiesContext
class DmSplitTest {

    private static final Duration WAIT = Duration.ofSeconds(30);
    private static final String DB_USER = "dm";
    private static final String DB_PASSWORD = "dm-test";
    private static final AppProcess DM_APP = new AppProcess("dm.app.jar");
    private static final GenericContainer<?> MYSQL = MySqlTestContainer.create("sns_dm", DB_USER, DB_PASSWORD);

    @BeforeAll
    static void startDatabase() {
        MYSQL.start();
    }

    @AfterAll
    static void stopDatabase() {
        MYSQL.stop();
    }

    @Autowired
    private TestWithdrawals testWithdrawals;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EmbeddedKafkaBroker embeddedKafka;

    @Autowired
    private Environment environment;

    @Autowired
    private RSAPrivateCrtKey privateKey;

    @Autowired
    private PushSocketHandler socketHandler;

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserBlockService userBlockService;

    @Autowired
    private TestUsers testUsers;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void startDmApp() throws Exception {
        launch();
    }

    @AfterEach
    void stopDmApp() throws InterruptedException {
        DM_APP.stop();
    }

    @Test
    @DisplayName("가입한 회원끼리 DM 앱으로 보내면 본 앱 소켓에 메시지와 배지 신호가 오고, 이름 변경과 정지가 DM 앱에 닿는다")
    void 따로_띄운_DM_앱에서_DM이_이어진다() throws Exception {
        User sender = signUp("dsender");
        User receiver = signUp("dreceiver");
        Cookie senderCookie = testUsers.cookie(sender);
        Cookie receiverCookie = testUsers.cookie(receiver);
        FakeSocketSession session = FakeSocketSession.connect(socketHandler, receiver.getId());
        long roomId = openRoom(senderCookie, receiver);
        awaitMember(receiverCookie);

        assertThat(dm("POST", "/api/chats/" + roomId + "/messages", senderCookie, "{\"content\":\"분리한 DM\"}")
                .statusCode()).isEqualTo(200);

        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(session.types()).containsExactlyInAnyOrder("chat-message", "chat-badge");
            assertThat(session.messages().filter(n -> n.get("type").asText().equals("chat-message"))
                    .map(n -> n.get("message").get("content").asText())).containsExactly("분리한 DM");
        });
        assertThat(JsonPath.<Integer>read(dm("GET", "/api/chats/unread-count", receiverCookie, null).body(), "$.count"))
                .isEqualTo(1);

        userService.updateUsername(sender.getId(), "drenamed");
        await().atMost(WAIT).untilAsserted(() -> assertThat(JsonPath.<List<String>>read(
                dm("GET", "/api/chats", receiverCookie, null).body(), "$.rooms[*].partnerUsername"))
                .containsExactly("drenamed"));

        userService.suspendUser(sender.getId(), "1d");
        await().atMost(WAIT).untilAsserted(() ->
                assertThat(dm("GET", "/api/chats", senderCookie, null).statusCode()).isEqualTo(403));
    }

    @Test
    @DisplayName("차단하면 DM 앱에서 차단한 쪽 전송은 403, 당한 쪽 전송은 전달되지 않고, 해제하면 다시 간다")
    void 차단과_해제가_DM_앱에_닿는다() throws Exception {
        User blocker = signUp("kblocker");
        User blocked = signUp("kblocked");
        Cookie blockerCookie = testUsers.cookie(blocker);
        Cookie blockedCookie = testUsers.cookie(blocked);
        long roomId = openRoom(blockerCookie, blocked);
        awaitMember(blockedCookie);
        String path = "/api/chats/" + roomId + "/messages";

        userBlockService.block(blocker.getId(), blocked.getId());
        await().atMost(WAIT).untilAsserted(() ->
                assertThat(dm("POST", path, blockerCookie, "{\"content\":\"차단한 쪽\"}").statusCode())
                        .isEqualTo(403));
        assertThat(dm("POST", path, blockedCookie, "{\"content\":\"차단 중\"}").statusCode()).isEqualTo(200);
        assertThat(dm("GET", path, blockerCookie, null).body()).doesNotContain("차단 중");

        userBlockService.unblock(blocker.getId(), blocked.getId());
        await().atMost(WAIT).untilAsserted(() ->
                assertThat(dm("POST", path, blockerCookie, "{\"content\":\"해제 뒤\"}").statusCode())
                        .isEqualTo(200));
        assertThat(dm("POST", path, blockedCookie, "{\"content\":\"답장\"}").statusCode()).isEqualTo(200);
        assertThat(dm("GET", path, blockerCookie, null).body()).contains("답장").doesNotContain("차단 중");
    }

    @Test
    @DisplayName("DM 앱이 멈춰도 본 앱 페이지는 열리고, 다시 켜면 그 사이의 탈퇴가 반영된다")
    void 멈춰도_본_앱_페이지는_열린다() throws Exception {
        User me = signUp("pme");
        User leaver = signUp("pleaver");
        Cookie cookie = testUsers.cookie(me);
        long roomId = openRoom(cookie, leaver);
        DM_APP.stop();

        for (String page : List.of("/", "/chat", "/chat/" + roomId, "/profile/" + leaver.getId())) {
            mockMvc.perform(get(page).cookie(cookie)).andExpect(status().isOk());
        }
        testWithdrawals.withdrawAndPurge(leaver);

        launch();

        await().atMost(WAIT).untilAsserted(() -> assertThat(JsonPath.<List<Object>>read(
                dm("GET", "/api/chats", cookie, null).body(), "$.rooms")).isEmpty());
    }

    @Test
    @DisplayName("DM 앱은 본 앱이 로그인 때 구운 액세스 쿠키를 받고, 쿠키가 없으면 401")
    void 로그인_쿠키가_통한다() throws Exception {
        signUp("lmember");
        Cookie access = mockMvc.perform(post("/api/users/login")
                        .contentType("application/json")
                        .content("{\"username\":\"lmember\",\"password\":\"Test1234!\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getCookie(AuthCookies.ACCESS);

        awaitMember(access);
        assertThat(dm("GET", "/api/chats", null, null).statusCode()).isEqualTo(401);
    }

    @Test
    @DisplayName("비밀번호를 바꾸면 DM 앱도 옛 액세스 토큰을 거절하고 새 토큰은 받는다")
    void 비밀번호_변경이_DM_앱에_닿는다() throws Exception {
        User me = signUp("wmember");
        Cookie old = testUsers.cookie(me);
        awaitMember(old);

        User changed = userService.changePassword(me.getId(), me.getPassword(), "Newpass12!");

        await().atMost(WAIT).untilAsserted(() ->
                assertThat(dm("GET", "/api/chats", old, null).statusCode()).isEqualTo(401));
        assertThat(dm("GET", "/api/chats", testUsers.cookie(changed), null).statusCode()).isEqualTo(200);
    }

    /** 회원 이벤트가 나가야 DM 앱에 사본이 생기므로, 저장소에 바로 넣지 않고 가입시킨다 */
    private User signUp(String username) {
        UserSignUpRequest request = new UserSignUpRequest();
        request.setUsername(username);
        request.setPassword("Test1234!");
        userService.signup(request);
        return userRepository.findByUsername(username).orElseThrow();
    }

    private void awaitMember(Cookie cookie) {
        await().atMost(WAIT).untilAsserted(() ->
                assertThat(dm("GET", "/api/chats", cookie, null).statusCode()).isEqualTo(200));
    }

    /** 본인과 상대의 사본이 생길 때까지(그 전에는 503, 404) 방 열기를 다시 시도한다 */
    private long openRoom(Cookie cookie, User partner) {
        return await().atMost(WAIT).until(() -> dm("POST", "/api/chats/with/" + partner.getId(), cookie, null),
                        response -> response.statusCode() == 200)
                .body().transform(body -> ((Number) JsonPath.read(body, "$.roomId")).longValue());
    }

    private HttpResponse<String> dm(String method, String path, Cookie cookie, String json)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(DM_APP.url() + path))
                .header("Content-Type", "application/json")
                .method(method, json == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json));
        if (cookie != null) {
            request.header("Cookie", cookie.getName() + "=" + cookie.getValue());
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private void launch() throws Exception {
        String publicKey = Base64.getEncoder().encodeToString(KeyFactory.getInstance("RSA")
                .generatePublic(new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent()))
                .getEncoded());
        DM_APP.start(Map.of(
                "SPRING_DATASOURCE_URL", MySqlTestContainer.jdbcUrl(MYSQL, "sns_dm"),
                "DM_DB_USERNAME", DB_USER,
                "DM_DB_PASSWORD", DB_PASSWORD,
                "JWT_PUBLIC_KEY", publicKey,
                "SPRING_KAFKA_BOOTSTRAP_SERVERS", embeddedKafka.getBrokersAsString(),
                "SPRING_DATA_REDIS_HOST", environment.getRequiredProperty("spring.data.redis.host"),
                "SPRING_DATA_REDIS_PORT", environment.getRequiredProperty("spring.data.redis.port")));
    }
}
