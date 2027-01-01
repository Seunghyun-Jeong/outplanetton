package com.example.sns;

import static org.assertj.core.api.Assertions.as;
import static org.assertj.core.api.InstanceOfAssertFactories.STRING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.notification.NotificationEvent;
import com.example.messages.json.EventJson;
import com.example.messages.notification.NotificationTopic;
import com.example.messages.notification.NotificationType;
import com.example.messages.support.MySqlTestContainer;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.push.PushSocketHandler;
import com.example.sns.service.PostService;
import com.example.sns.support.AppProcess;
import com.example.sns.support.FakeSocketSession;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.util.UUID;
import jakarta.servlet.http.Cookie;
import org.springframework.boot.test.web.server.LocalServerPort;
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
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;

/**
 * 본 앱(이 테스트의 컨텍스트)과 알림 앱(bootJar를 띄운 별도 프로세스)을 Kafka, HTTP, Redis로 이어 확인한다.
 *
 * 알림 앱은 운영 설정 그대로 뜨고 MySQL에는 자기 스키마 권한만 있는 계정으로 붙는다. 그래서 본 앱 테이블을
 * 읽는 코드가 남아 있으면 여기서 드러난다.
 *
 * 컨텍스트를 끝나고 버린다. 릴레이 스케줄러를 켠 컨텍스트가 남으면 다른 테스트가 만든 Outbox 줄에 끼어든다.
 */
// 요청 ID 테스트만 실제 서버로 보낸다. MockMvc에는 요청 ID를 MDC에 넣는 리스너가 없다
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:notificationsplit;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1",
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "notification.outbox.relay.enabled=true"
})
@AutoConfigureMockMvc
@EmbeddedKafka(topics = {NotificationTopic.NAME, NotificationTopic.DLT}, partitions = 3,
        brokerProperties = "auto.create.topics.enable=false")
@DirtiesContext
class NotificationSplitTest {

    private static final Duration WAIT = Duration.ofSeconds(30);
    private static final String DB_USER = "noti";
    private static final String DB_PASSWORD = "noti-test";
    private static final AppProcess NOTIFICATION_APP = new AppProcess("notification.app.jar");

    private static final GenericContainer<?> MYSQL =
            MySqlTestContainer.create("sns_notification", DB_USER, DB_PASSWORD);

    @DynamicPropertySource
    static void notificationApp(DynamicPropertyRegistry registry) {
        registry.add("notification.client.base-url", NOTIFICATION_APP::url);
    }

    @BeforeAll
    static void startDatabase() {
        MYSQL.start();
    }

    @AfterAll
    static void stopDatabase() {
        MYSQL.stop();
    }

    @LocalServerPort
    private int port;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EmbeddedKafkaBroker embeddedKafka;

    @Autowired
    private Environment environment;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private EventJson eventJson;

    @Autowired
    private PushSocketHandler socketHandler;

    @Autowired
    private PostService postService;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    @BeforeEach
    void startNotificationApp() throws Exception {
        launch();
    }

    @AfterEach
    void stopNotificationApp() throws InterruptedException {
        NOTIFICATION_APP.stop();
    }

    @Test
    @DisplayName("좋아요와 댓글이 알림 앱에 저장돼 목록에 이름, 댓글 내용과 함께 나오고 배지 푸시가 오며, 글을 지우면 사라진다")
    void 따로_띄운_알림_앱에_저장된다() throws Exception {
        User author = testUsers.create("sauthor");
        User actor = testUsers.create("sactor");
        Post post = testPosts.create(author);
        FakeSocketSession session = FakeSocketSession.connect(socketHandler, author.getId());

        like(actor, post);
        comment(actor, post, "분리한 댓글");

        await().atMost(WAIT).untilAsserted(() -> {
            String list = list(author);
            assertThat(JsonPath.<List<String>>read(list, "$.notifications[*].type"))
                    .containsExactlyInAnyOrder("POST_LIKE", "COMMENT");
            assertThat(JsonPath.<List<String>>read(list, "$.notifications[*].actorUsername"))
                    .containsOnly("sactor");
            assertThat(JsonPath.<List<String>>read(list, "$.notifications[?(@.type == 'COMMENT')].commentContent"))
                    .containsExactly("분리한 댓글");
            assertThat(session.messages())
                    .anyMatch(m -> m.get("type").asText().equals("noti-badge") && m.get("count").asInt() == 2);
        });

        postService.deletePost(post.getId(), author.getUsername(), "USER");

        await().atMost(WAIT).untilAsserted(() -> assertThat(unreadCount(author)).isZero());
        assertThat(JsonPath.<List<Object>>read(list(author), "$.notifications")).isEmpty();
    }

    @Test
    @DisplayName("알림 앱이 멈춰도 좋아요, 댓글, 메인 페이지는 되고 알림 API만 503이며, 다시 켜면 밀린 알림이 들어온다")
    void 멈춘_동안의_알림은_다시_켜면_들어온다() throws Exception {
        User author = testUsers.create("pauthor");
        User actor = testUsers.create("pactor");
        Post post = testPosts.create(author);
        NOTIFICATION_APP.stop();

        like(actor, post);
        comment(actor, post, "꺼진 동안의 댓글");
        mockMvc.perform(get("/").cookie(testUsers.cookie(author))).andExpect(status().isOk());
        mockMvc.perform(get("/api/notifications").cookie(testUsers.cookie(author)))
                .andExpect(status().isServiceUnavailable());
        mockMvc.perform(get("/api/notifications/unread-count").cookie(testUsers.cookie(author)))
                .andExpect(status().isServiceUnavailable());
        mockMvc.perform(post("/api/notifications/read").cookie(testUsers.cookie(author)))
                .andExpect(status().isServiceUnavailable());

        launch();

        await().atMost(WAIT).untilAsserted(() -> assertThat(unreadCount(author)).isEqualTo(2));
    }

    @Test
    @DisplayName("같은 이벤트가 두 번 와도 알림은 한 건이다")
    void 중복_이벤트는_한_번만_반영한다() throws Exception {
        User author = testUsers.create("uauthor");
        User actor = testUsers.create("uactor");
        NotificationEvent duplicated = event(author, actor, NotificationType.COMMENT);

        send(author, duplicated);
        send(author, duplicated);
        // 같은 키라 같은 파티션에서 뒤에 처리된다. 이게 보이면 앞의 두 건은 처리가 끝났다
        send(author, event(author, actor, NotificationType.FOLLOW));

        await().atMost(WAIT).untilAsserted(() ->
                assertThat(JsonPath.<List<String>>read(list(author), "$.notifications[*].type")).contains("FOLLOW"));
        assertThat(JsonPath.<List<String>>read(list(author), "$.notifications[*].type"))
                .containsExactlyInAnyOrder("FOLLOW", "COMMENT");
    }

    @Test
    @DisplayName("꺼진 동안 쌓인 중복, 취소, 다시 팔로우를 한꺼번에 받아도 MySQL에 맞게 남는다")
    void 쌓인_이벤트를_한꺼번에_반영한다() throws Exception {
        User author = testUsers.create("bauthor");
        User actor = testUsers.create("bactor");
        User other = testUsers.create("bother");
        NOTIFICATION_APP.stop();

        // 같은 키라 한 파티션에 쌓여, 다시 켜면 여러 건이 한 배치로 온다
        NotificationEvent comment = event(author, actor, NotificationType.COMMENT);
        send(author, event(author, actor, NotificationType.FOLLOW));
        send(author, comment);
        send(author, comment);
        send(author, cancel(author, actor));
        send(author, event(author, actor, NotificationType.FOLLOW));
        send(author, event(author, other, NotificationType.FOLLOW));
        send(author, cancel(author, other));
        send(author, event(author, other, NotificationType.MENTION));
        launch();

        await().atMost(WAIT).untilAsserted(() ->
                assertThat(JsonPath.<List<String>>read(list(author), "$.notifications[*].type")).contains("MENTION"));
        assertThat(JsonPath.<List<String>>read(list(author), "$.notifications[*].type"))
                .containsExactlyInAnyOrder("FOLLOW", "COMMENT", "MENTION");
    }

    @Test
    @DisplayName("좋아요 요청의 ID로 알림 앱의 JSON 파일 로그에서 그 이벤트의 처리 결과를 찾을 수 있다")
    void 요청_ID가_알림_앱의_파일_로그까지_간다() throws Exception {
        User author = testUsers.create("iauthor");
        Post post = testPosts.create(author);
        String requestId = UUID.randomUUID().toString().replace("-", "");
        Cookie cookie = testUsers.cookie(testUsers.create("iactor"));

        HttpResponse<Void> response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/posts/" + post.getId() + "/like"))
                .header("Cookie", cookie.getName() + "=" + cookie.getValue())
                .header("X-Request-Id", requestId)
                .PUT(HttpRequest.BodyPublishers.noBody())
                .build(), HttpResponse.BodyHandlers.discarding());

        assertThat(response.statusCode()).isEqualTo(200);
        await().atMost(WAIT).untilAsserted(() ->
                assertThat(Files.readAllLines(NOTIFICATION_APP.logFile("sns-notification")))
                        .filteredOn(line -> line.contains(requestId))
                        .singleElement(as(STRING))
                        .contains("\"http.request.id\":\"" + requestId + "\"", "알림 이벤트 처리", "결과=반영"));
    }

    private NotificationEvent cancel(User recipient, User actor) {
        return NotificationEvent.cancelled(recipient.getId(), actor.getId(), NotificationType.FOLLOW, null);
    }

    private void launch() throws IOException {
        NOTIFICATION_APP.start(Map.of(
                "SPRING_DATASOURCE_URL", MySqlTestContainer.jdbcUrl(MYSQL, "sns_notification"),
                "NOTIFICATION_DB_USERNAME", DB_USER,
                "NOTIFICATION_DB_PASSWORD", DB_PASSWORD,
                "SPRING_KAFKA_BOOTSTRAP_SERVERS", embeddedKafka.getBrokersAsString(),
                "SPRING_DATA_REDIS_HOST", environment.getRequiredProperty("spring.data.redis.host"),
                "SPRING_DATA_REDIS_PORT", environment.getRequiredProperty("spring.data.redis.port")));
    }

    private void like(User user, Post post) throws Exception {
        mockMvc.perform(put("/api/posts/{id}/like", post.getId()).cookie(testUsers.cookie(user)))
                .andExpect(status().isOk());
    }

    private void comment(User user, Post post, String content) throws Exception {
        mockMvc.perform(post("/api/posts/{id}/comments", post.getId()).cookie(testUsers.cookie(user))
                        .contentType("application/json")
                        .content("{\"content\":\"" + content + "\"}"))
                .andExpect(status().isOk());
    }

    private String list(User user) throws Exception {
        return mockMvc.perform(get("/api/notifications").cookie(testUsers.cookie(user)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private int unreadCount(User user) throws Exception {
        String body = mockMvc.perform(get("/api/notifications/unread-count").cookie(testUsers.cookie(user)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.count");
    }

    /** 글과 댓글이 없는 알림 이벤트. 목록은 지워진 대상의 알림을 빼므로 회원만 가리킨다 */
    private NotificationEvent event(User recipient, User actor, NotificationType type) {
        return new NotificationEvent(java.util.UUID.randomUUID().toString(), NotificationEvent.Action.CREATE, type,
                recipient.getId(), actor.getId(), null, null, LocalDateTime.now(), null);
    }

    private void send(User recipient, NotificationEvent event) {
        kafkaTemplate.send(NotificationTopic.NAME, recipient.getId().toString(), eventJson.write(event));
    }
}
