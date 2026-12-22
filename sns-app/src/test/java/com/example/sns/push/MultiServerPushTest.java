package com.example.sns.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.messages.push.PushPublisher;
import com.example.sns.SnsApplication;
import com.example.sns.service.ChatService;
import com.example.sns.support.FakeSocketSession;
import com.example.sns.support.TestUsers;
import com.example.sns.entity.User;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 서버 두 대(같은 JVM의 Spring 컨텍스트 두 개, 같은 DB, 같은 Redis)로 푸시가 서버를 건너가는지 본다.
 * 실제 WebSocket 대신 가짜 세션을 한쪽 서버의 핸들러에 붙인다. 소켓 연결은 PushSocketHandlerTest가 다룬다.
 *
 * DB는 이 테스트만 쓰는 이름이어야 한다. 다른 테스트의 testdb를 쓰면 이 컨텍스트가 닫힐 때
 * create-drop이 캐시된 다른 컨텍스트의 표를 지운다.
 */
class MultiServerPushTest {

    private static final String DB_URL = "jdbc:h2:mem:multiserverpush;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1";
    private static final Duration WAIT = Duration.ofSeconds(5);

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 알림 앱 대신 안 읽은 수를 1이라고 답한다. 알림 앱까지 붙인 확인은 NotificationSplitTest가 한다 */
    private HttpServer notificationApp;

    private ConfigurableApplicationContext serverA;
    private ConfigurableApplicationContext serverB;

    @BeforeEach
    void startServers() throws IOException {
        notificationApp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        notificationApp.createContext("/", exchange -> {
            byte[] body = "{\"count\":1}".getBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        notificationApp.start();
        // 표는 A가 만들고 A가 마지막에 지운다. B는 그 표를 같이 쓰기만 한다
        serverA = start("create-drop");
        serverB = start("none");
    }

    @AfterEach
    void stopServers() {
        serverB.close();
        serverA.close();
        notificationApp.stop(0);
    }

    private ConfigurableApplicationContext start(String ddlAuto) {
        return new SpringApplicationBuilder(SnsApplication.class).run(
                "--spring.datasource.url=" + DB_URL,
                "--spring.jpa.hibernate.ddl-auto=" + ddlAuto,
                "--notification.client.base-url=http://127.0.0.1:" + notificationApp.getAddress().getPort(),
                "--server.port=0",
                "--management.server.port=-1");
    }

    @Test
    @DisplayName("받는 사람이 다른 서버에 접속해 있어도 알림 배지 푸시가 간다")
    void 다른_서버에_접속한_사람에게_알림_배지가_간다() throws Exception {
        User recipient = users().create("recvA");
        FakeSocketSession session = connect(serverA, recipient.getId());

        publishBadge(serverB, recipient.getId());

        awaitMessage(session, "{\"type\":\"noti-badge\",\"count\":1}");
    }

    @Test
    @DisplayName("접속하지 않은 사람에게는 어느 서버도 보내지 않는다")
    void 접속하지_않은_사람에게는_보내지_않는다() {
        User recipient = users().create("recvB");
        FakeSocketSession stranger = connect(serverA, 99_999L);

        publishBadge(serverB, recipient.getId());

        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(received(serverA, "no_session")).isEqualTo(1);
            assertThat(received(serverB, "no_session")).isEqualTo(1);
        });
        assertThat(received(serverA, "sent")).isZero();
        assertThat(received(serverB, "sent")).isZero();
        assertThat(stranger.messages()).isEmpty();
    }

    @Test
    @DisplayName("한 서버가 내려가도 나머지 서버의 푸시는 계속 간다")
    void 한_서버가_내려가도_나머지는_계속_간다() throws Exception {
        User recipient = users().create("recvC");
        FakeSocketSession session = connect(serverA, recipient.getId());

        serverB.close();
        publishBadge(serverA, recipient.getId());

        awaitMessage(session, "{\"type\":\"noti-badge\",\"count\":1}");
    }

    @Test
    @DisplayName("다른 서버에서 DM을 보내면 받는 사람의 세션이 메시지와 배지를 받는다")
    void 다른_서버에서_보낸_DM이_간다() throws Exception {
        User sender = users().create("senderD");
        User receiver = users().create("recvD");
        FakeSocketSession session = connect(serverA, receiver.getId());
        ChatService chat = serverB.getBean(ChatService.class);
        Long roomId = chat.openRoom(sender.getId(), receiver.getId());

        chat.sendMessage(sender.getId(), roomId, "안녕");

        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(session.types()).containsExactlyInAnyOrder("chat-message", "chat-badge");
        });
        JsonNode message = session.messages().filter(n -> n.get("type").asText().equals("chat-message")).findFirst().orElseThrow();
        assertThat(message.get("message").get("content").asText()).isEqualTo("안녕");
        JsonNode badge = session.messages().filter(n -> n.get("type").asText().equals("chat-badge")).findFirst().orElseThrow();
        assertThat(badge.get("count").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("롤백된 트랜잭션 안에서 발행한 푸시는 나가지 않는다")
    void 롤백되면_나가지_않는다() {
        FakeSocketSession session = connect(serverA, 5L);
        PushPublisher publisher = serverB.getBean(PushPublisher.class);
        TransactionTemplate tx = new TransactionTemplate(serverB.getBean(PlatformTransactionManager.class));

        tx.executeWithoutResult(status -> {
            publisher.notificationBadge(5L, null);
            status.setRollbackOnly();
        });
        tx.executeWithoutResult(status -> publisher.chatBadge(5L));

        await().atMost(WAIT).untilAsserted(() -> assertThat(session.types()).containsExactly("chat-badge"));
        assertThat(published(serverB, "ok")).isEqualTo(1);
    }

    @Test
    @DisplayName("한 사람에게 차례로 발행한 푸시는 받는 서버에서 같은 순서로 한 스레드가 보낸다")
    void 발행한_순서대로_한_스레드가_보낸다() {
        FakeSocketSession session = connect(serverA, 6L);
        PushPublisher publisher = serverB.getBean(PushPublisher.class);

        for (int i = 0; i < 100; i++) {
            publisher.content(6L, Map.of("type", "chat-read", "roomId", i));
        }

        await().atMost(WAIT).untilAsserted(() -> assertThat(session.messages()).hasSize(100));
        assertThat(session.messages().map(n -> n.get("roomId").asInt()).toList())
                .containsExactlyElementsOf(java.util.stream.IntStream.range(0, 100).boxed().toList());
        // 순서를 스레드 경합 운에 맡기지 않고 받은 푸시를 한 스레드가 차례로 처리하는지도 본다
        assertThat(session.sendingThreads()).hasSize(1);
    }

    @Test
    @DisplayName("알림 푸시 지연은 세션이 있는 서버에서만 기록된다")
    void 푸시_지연은_세션이_있는_서버에서만_기록된다() throws Exception {
        User recipient = users().create("recvE");
        FakeSocketSession session = connect(serverA, recipient.getId());

        publishBadge(serverB, recipient.getId());

        awaitMessage(session, "{\"type\":\"noti-badge\",\"count\":1}");
        await().atMost(WAIT).untilAsserted(() -> assertThat(received(serverB, "no_session")).isEqualTo(1));
        assertThat(pushedCount(serverA)).isEqualTo(1);
        assertThat(pushedCount(serverB)).isZero();
    }

    private TestUsers users() {
        return serverA.getBean(TestUsers.class);
    }

    private long received(ConfigurableApplicationContext server, String result) {
        return (long) server.getBean(MeterRegistry.class).get("push.receive").tag("result", result).counter().count();
    }

    private long published(ConfigurableApplicationContext server, String result) {
        return (long) server.getBean(MeterRegistry.class).get("push.publish").tag("result", result).counter().count();
    }

    private long pushedCount(ConfigurableApplicationContext server) {
        return server.getBean(MeterRegistry.class).get("notification.delivery.latency").tag("stage", "pushed").timer().count();
    }

    private void awaitMessage(FakeSocketSession session, String json) throws Exception {
        JsonNode expected = objectMapper.readTree(json);
        await().atMost(WAIT).untilAsserted(() -> assertThat(session.messages()).contains(expected));
    }

    private static FakeSocketSession connect(ConfigurableApplicationContext server, Long userId) {
        return FakeSocketSession.connect(server.getBean(PushSocketHandler.class), userId);
    }

    /** 알림 앱이 내는 것과 같은 알림 배지 신호 */
    private void publishBadge(ConfigurableApplicationContext server, Long userId) {
        server.getBean(PushPublisher.class).notificationBadge(userId, LocalDateTime.now());
    }
}
