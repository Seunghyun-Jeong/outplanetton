package com.example.sns.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.sns.SnsApplication;
import com.example.sns.config.PushSocketHandler;
import com.example.sns.entity.Notification;
import com.example.sns.entity.User;
import com.example.sns.event.NotificationEvent;
import com.example.sns.service.ChatService;
import com.example.sns.service.NotificationService;
import com.example.sns.support.TestUsers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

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

    /** 가짜 세션으로 메시지를 보낸 스레드 이름 */
    private final Set<String> sendingThreads = new CopyOnWriteArraySet<>();

    private ConfigurableApplicationContext serverA;
    private ConfigurableApplicationContext serverB;

    @BeforeEach
    void startServers() {
        // 표는 A가 만들고 A가 마지막에 지운다. B는 그 표를 같이 쓰기만 한다
        serverA = start("create-drop");
        serverB = start("none");
    }

    @AfterEach
    void stopServers() {
        serverB.close();
        serverA.close();
    }

    private ConfigurableApplicationContext start(String ddlAuto) {
        return new SpringApplicationBuilder(SnsApplication.class).run(
                "--spring.datasource.url=" + DB_URL,
                "--spring.jpa.hibernate.ddl-auto=" + ddlAuto,
                "--server.port=0",
                "--management.server.port=-1");
    }

    @Test
    @DisplayName("받는 사람이 다른 서버에 접속해 있어도 알림 배지 푸시가 간다")
    void 다른_서버에_접속한_사람에게_알림_배지가_간다() throws Exception {
        User recipient = users().create("recvA");
        User actor = users().create("actorA");
        List<String> received = connect(serverA, recipient.getId());

        serverB.getBean(NotificationService.class).apply(NotificationEvent.created(recipient, actor, Notification.Type.FOLLOW, null));

        // 숫자가 1이면 알림이 커밋된 뒤에 셌다는 뜻이다. 커밋 전이면 0이다
        awaitMessage(received, "{\"type\":\"noti-badge\",\"count\":1}");
    }

    @Test
    @DisplayName("접속하지 않은 사람에게는 어느 서버도 보내지 않는다")
    void 접속하지_않은_사람에게는_보내지_않는다() {
        User recipient = users().create("recvB");
        User actor = users().create("actorB");
        List<String> receivedByStranger = connect(serverA, 99_999L);

        serverB.getBean(NotificationService.class).apply(NotificationEvent.created(recipient, actor, Notification.Type.FOLLOW, null));

        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(received(serverA, "no_session")).isEqualTo(1);
            assertThat(received(serverB, "no_session")).isEqualTo(1);
        });
        assertThat(received(serverA, "sent")).isZero();
        assertThat(received(serverB, "sent")).isZero();
        assertThat(receivedByStranger).isEmpty();
    }

    @Test
    @DisplayName("한 서버가 내려가도 나머지 서버의 푸시는 계속 간다")
    void 한_서버가_내려가도_나머지는_계속_간다() throws Exception {
        User recipient = users().create("recvC");
        User actor = users().create("actorC");
        List<String> received = connect(serverA, recipient.getId());

        serverB.close();
        serverA.getBean(NotificationService.class).apply(NotificationEvent.created(recipient, actor, Notification.Type.FOLLOW, null));

        awaitMessage(received, "{\"type\":\"noti-badge\",\"count\":1}");
    }

    @Test
    @DisplayName("다른 서버에서 DM을 보내면 받는 사람의 세션이 메시지와 배지를 받는다")
    void 다른_서버에서_보낸_DM이_간다() throws Exception {
        User sender = users().create("senderD");
        User receiver = users().create("recvD");
        List<String> received = connect(serverA, receiver.getId());
        ChatService chat = serverB.getBean(ChatService.class);
        Long roomId = chat.openRoom(sender.getId(), receiver.getId());

        chat.sendMessage(sender.getId(), roomId, "안녕");

        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(types(received)).containsExactlyInAnyOrder("chat-message", "chat-badge");
        });
        JsonNode message = nodes(received).filter(n -> n.get("type").asText().equals("chat-message")).findFirst().orElseThrow();
        assertThat(message.get("message").get("content").asText()).isEqualTo("안녕");
        JsonNode badge = nodes(received).filter(n -> n.get("type").asText().equals("chat-badge")).findFirst().orElseThrow();
        assertThat(badge.get("count").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("롤백된 트랜잭션 안에서 발행한 푸시는 나가지 않는다")
    void 롤백되면_나가지_않는다() {
        List<String> received = connect(serverA, 5L);
        PushPublisher publisher = serverB.getBean(PushPublisher.class);
        TransactionTemplate tx = new TransactionTemplate(serverB.getBean(PlatformTransactionManager.class));

        tx.executeWithoutResult(status -> {
            publisher.notificationBadge(5L, null);
            status.setRollbackOnly();
        });
        tx.executeWithoutResult(status -> publisher.chatBadge(5L));

        await().atMost(WAIT).untilAsserted(() -> assertThat(types(received)).containsExactly("chat-badge"));
        assertThat(published(serverB, "ok")).isEqualTo(1);
    }

    @Test
    @DisplayName("한 사람에게 차례로 발행한 푸시는 받는 서버에서 같은 순서로 한 스레드가 보낸다")
    void 발행한_순서대로_한_스레드가_보낸다() {
        List<String> received = connect(serverA, 6L);
        PushPublisher publisher = serverB.getBean(PushPublisher.class);

        for (int i = 0; i < 100; i++) {
            publisher.content(6L, Map.of("type", "chat-read", "roomId", i));
        }

        await().atMost(WAIT).untilAsserted(() -> assertThat(nodes(received)).hasSize(100));
        assertThat(nodes(received).map(n -> n.get("roomId").asInt()).toList())
                .containsExactlyElementsOf(java.util.stream.IntStream.range(0, 100).boxed().toList());
        // 순서를 스레드 경합 운에 맡기지 않고 받은 푸시를 한 스레드가 차례로 처리하는지도 본다
        assertThat(sendingThreads).hasSize(1);
    }

    @Test
    @DisplayName("알림 푸시 지연은 세션이 있는 서버에서만 기록된다")
    void 푸시_지연은_세션이_있는_서버에서만_기록된다() throws Exception {
        User recipient = users().create("recvE");
        User actor = users().create("actorE");
        List<String> received = connect(serverA, recipient.getId());

        serverB.getBean(NotificationService.class).apply(NotificationEvent.created(recipient, actor, Notification.Type.FOLLOW, null));

        awaitMessage(received, "{\"type\":\"noti-badge\",\"count\":1}");
        await().atMost(WAIT).untilAsserted(() -> assertThat(received(serverB, "no_session")).isEqualTo(1));
        assertThat(pushedCount(serverA)).isEqualTo(1);
        assertThat(pushedCount(serverB)).isZero();
        assertThat(serverB.getBean(MeterRegistry.class).get("notification.delivery.latency").tag("stage", "saved").timer().count()).isEqualTo(1);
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

    private void awaitMessage(List<String> received, String json) throws Exception {
        JsonNode expected = objectMapper.readTree(json);
        await().atMost(WAIT).untilAsserted(() -> assertThat(nodes(received)).contains(expected));
    }

    /** 하트비트 ping은 빼고 센다 */
    private java.util.stream.Stream<JsonNode> nodes(List<String> received) {
        return received.stream().map(this::parse).filter(n -> !n.get("type").asText().equals("ping"));
    }

    private List<String> types(List<String> received) {
        return nodes(received).map(n -> n.get("type").asText()).toList();
    }

    private JsonNode parse(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** server의 핸들러에 userId의 가짜 세션을 붙이고, 그 세션으로 나간 메시지 목록을 돌려준다 */
    private List<String> connect(ConfigurableApplicationContext server, Long userId) {
        List<String> received = new CopyOnWriteArrayList<>();
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getAttributes()).thenReturn(Map.of("userId", userId));
        when(session.isOpen()).thenReturn(true);
        try {
            doAnswer(inv -> {
                received.add(((TextMessage) inv.getArgument(0)).getPayload());
                sendingThreads.add(Thread.currentThread().getName());
                return null;
            }).when(session).sendMessage(any(TextMessage.class));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        server.getBean(PushSocketHandler.class).afterConnectionEstablished(session);
        return received;
    }
}
