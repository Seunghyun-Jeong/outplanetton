package com.example.sns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEventJson;
import com.example.messages.notification.NotificationTopic;
import com.example.messages.notification.NotificationType;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.push.PushSocketHandler;
import com.example.sns.repository.PostRepository;
import com.example.sns.service.PostService;
import com.example.sns.support.FakeSocketSession;
import com.example.sns.support.TestUsers;
import com.jayway.jsonpath.JsonPath;
import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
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
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * 본 앱(이 테스트의 컨텍스트)과 알림 앱(bootJar를 띄운 별도 프로세스)을 Kafka, HTTP, Redis로 이어 확인한다.
 *
 * 알림 앱은 운영 설정 그대로 뜨고 MySQL에는 자기 스키마 권한만 있는 계정으로 붙는다. 그래서 본 앱 테이블을
 * 읽는 코드가 남아 있으면 여기서 드러난다.
 *
 * 컨텍스트를 끝나고 버린다. 릴레이 스케줄러를 켠 컨텍스트가 남으면 다른 테스트가 만든 Outbox 줄에 끼어든다.
 */
@SpringBootTest(properties = {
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
    private static final Duration START_TIMEOUT = Duration.ofSeconds(90);
    private static final String DB_USER = "noti";
    private static final String DB_PASSWORD = "noti-test";
    private static final int APP_PORT = freePort();
    private static final int MANAGEMENT_PORT = freePort();

    // MYSQL_USER로 만든 계정은 MYSQL_DATABASE 스키마에만 권한이 있다
    private static final GenericContainer<?> MYSQL = new GenericContainer<>("mysql:8.4")
            .withEnv("MYSQL_ROOT_PASSWORD", "root-test")
            .withEnv("MYSQL_DATABASE", "sns_notification")
            .withEnv("MYSQL_USER", DB_USER)
            .withEnv("MYSQL_PASSWORD", DB_PASSWORD)
            .withExposedPorts(3306)
            // 초기화하는 동안 뜨는 임시 서버(port: 0)가 아니라 실제 서버가 뜰 때까지 기다린다
            .waitingFor(Wait.forLogMessage(".*ready for connections.*port: 3306 .*\\n", 1));

    @DynamicPropertySource
    static void notificationApp(DynamicPropertyRegistry registry) {
        registry.add("notification.client.base-url", () -> "http://127.0.0.1:" + APP_PORT);
    }

    @BeforeAll
    static void startDatabase() {
        MYSQL.start();
    }

    @AfterAll
    static void stopDatabase() {
        MYSQL.stop();
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EmbeddedKafkaBroker embeddedKafka;

    @Autowired
    private Environment environment;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private NotificationEventJson eventJson;

    @Autowired
    private PushSocketHandler socketHandler;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private PostService postService;

    @Autowired
    private TestUsers testUsers;

    private final HttpClient http = HttpClient.newHttpClient();
    private Process notificationApp;
    private Path appDir;

    @BeforeEach
    void startNotificationApp() throws Exception {
        // 빈 폴더에서 띄운다. 저장소의 secrets.properties(실제 계정)를 읽지 않게 하려는 것이다
        appDir = Files.createTempDirectory("notification-app");
        launch();
    }

    @AfterEach
    void stopNotificationApp() throws InterruptedException {
        stop();
    }

    @Test
    @DisplayName("좋아요와 댓글이 알림 앱에 저장돼 목록에 이름, 댓글 내용과 함께 나오고 배지 푸시가 오며, 글을 지우면 사라진다")
    void 따로_띄운_알림_앱에_저장된다() throws Exception {
        User author = testUsers.create("sauthor");
        User actor = testUsers.create("sactor");
        Post post = createPost(author);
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
        Post post = createPost(author);
        stop();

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

    private void launch() throws IOException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder builder = new ProcessBuilder(java, "-jar", System.getProperty("notification.app.jar"))
                .directory(appDir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log()));
        builder.environment().putAll(Map.of(
                "SERVER_PORT", String.valueOf(APP_PORT),
                "MANAGEMENT_PORT", String.valueOf(MANAGEMENT_PORT),
                "SPRING_DATASOURCE_URL", "jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(3306)
                        + "/sns_notification?serverTimezone=UTC&characterEncoding=UTF-8",
                "NOTIFICATION_DB_USERNAME", DB_USER,
                "NOTIFICATION_DB_PASSWORD", DB_PASSWORD,
                "SPRING_KAFKA_BOOTSTRAP_SERVERS", embeddedKafka.getBrokersAsString(),
                "SPRING_DATA_REDIS_HOST", environment.getRequiredProperty("spring.data.redis.host"),
                "SPRING_DATA_REDIS_PORT", environment.getRequiredProperty("spring.data.redis.port"),
                "SPRING_JPA_SHOW_SQL", "false"));
        notificationApp = builder.start();

        HttpRequest health = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + MANAGEMENT_PORT + "/actuator/health")).build();
        await().atMost(START_TIMEOUT).pollInterval(Duration.ofMillis(500)).ignoreExceptionsInstanceOf(IOException.class)
                .failFast(() -> {
                    if (!notificationApp.isAlive()) {
                        throw new IllegalStateException("알림 앱이 죽었다:\n" + Files.readString(log().toPath()));
                    }
                })
                .until(() -> http.send(health, HttpResponse.BodyHandlers.discarding()).statusCode() == 200);
    }

    private void stop() throws InterruptedException {
        notificationApp.destroy();
        if (!notificationApp.waitFor(20, TimeUnit.SECONDS)) {
            notificationApp.destroyForcibly().waitFor();
        }
    }

    private File log() {
        return appDir.resolve("app.log").toFile();
    }

    private void like(User user, Post post) throws Exception {
        mockMvc.perform(post("/api/posts/{id}/like", post.getId()).cookie(testUsers.cookie(user)))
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

    private Post createPost(User writer) {
        Post p = new Post();
        p.setAuthor(writer);
        p.setContent("글");
        p.setImageUrl("/uploads/test.png");
        p.setCreatedAt(LocalDateTime.now());
        return postRepository.save(p);
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
