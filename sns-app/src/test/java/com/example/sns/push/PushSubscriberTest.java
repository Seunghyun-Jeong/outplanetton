package com.example.sns.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.notification.NotificationDeliveryMetrics.Stage;
import com.example.messages.push.PushMessage;
import com.example.sns.exception.NotificationUnavailableException;
import com.example.sns.service.BadgeService;
import com.example.sns.support.FakeSocketSession;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.DefaultMessage;

/**
 * 받은 서버가 하는 일: 이 서버에 세션이 있을 때만 배지를 세서 보내고, 알림 푸시 지연은 실제로 보냈을 때만 기록한다.
 * 알림 배지는 알림 앱을 불러 세므로 다른 스레드에서 나간다.
 */
class PushSubscriberTest {

    private static final Duration WAIT = Duration.ofSeconds(2);

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final PushSocketHandler socketHandler = new PushSocketHandler(objectMapper);
    private final BadgeService badgeService = mock(BadgeService.class);
    private final NotificationDeliveryMetrics deliveryMetrics = mock(NotificationDeliveryMetrics.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final PushSubscriber subscriber = new PushSubscriber(
            objectMapper, socketHandler, badgeService, deliveryMetrics, new PushMetrics(registry, socketHandler));
    private final LocalDateTime occurredAt = LocalDateTime.now().minusNanos(5_000_000);
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void stop() {
        release.countDown();
        subscriber.stop();
    }

    @Test
    @DisplayName("세션이 있으면 알림 배지를 세서 보내고 푸시 지연을 기록한다")
    void 세션이_있으면_세서_보낸다() {
        FakeSocketSession session = connect(1L);
        when(badgeService.unreadNotifications(1L)).thenReturn(3L);

        receive(PushMessage.notificationBadge(1L, occurredAt));

        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(session.messages()).containsExactly(json("{\"type\":\"noti-badge\",\"count\":3}"));
            verify(deliveryMetrics).record(Stage.PUSHED, occurredAt);
            assertThat(received("sent")).isEqualTo(1);
            assertThat(registry.get("push.delivery.latency").timer().count()).isEqualTo(1);
        });
    }

    @Test
    @DisplayName("이 서버에 세션이 없으면 배지를 세지 않고 푸시 지연도 기록하지 않는다")
    void 세션이_없으면_세지_않는다() {
        receive(PushMessage.notificationBadge(1L, occurredAt));

        verifyNoInteractions(badgeService);
        verify(deliveryMetrics, never()).record(Stage.PUSHED, occurredAt);
        assertThat(received("no_session")).isEqualTo(1);
        assertThat(registry.get("push.delivery.latency").timer().count()).isZero();
    }

    @Test
    @DisplayName("알림이 생긴 시각이 없는 신호(알림 취소)는 보내도 푸시 지연을 기록하지 않는다")
    void 취소는_푸시_지연을_기록하지_않는다() {
        FakeSocketSession session = connect(1L);
        when(badgeService.unreadNotifications(1L)).thenReturn(0L);

        receive(PushMessage.notificationBadge(1L, null));

        await().atMost(WAIT).untilAsserted(() -> assertThat(received("sent")).isEqualTo(1));
        assertThat(session.messages()).hasSize(1);
        verifyNoInteractions(deliveryMetrics);
    }

    @Test
    @DisplayName("알림 수를 세지 못하면 0을 보내지 않고 아무것도 보내지 않으며, 다음 신호는 다시 센다")
    void 세지_못하면_보내지_않는다() {
        FakeSocketSession session = connect(1L);
        when(badgeService.unreadNotifications(1L))
                .thenThrow(new NotificationUnavailableException(new IOException("연결 실패")))
                .thenReturn(2L);

        receive(PushMessage.notificationBadge(1L, occurredAt));
        // 첫 신호를 세기 시작하기 전에 오면 둘이 합쳐진다
        await().atMost(WAIT).untilAsserted(() -> verify(badgeService).unreadNotifications(1L));
        receive(PushMessage.notificationBadge(1L, null));

        await().atMost(WAIT).untilAsserted(() -> assertThat(received("sent")).isEqualTo(1));
        assertThat(session.messages()).containsExactly(json("{\"type\":\"noti-badge\",\"count\":2}"));
        verifyNoInteractions(deliveryMetrics);
    }

    @Test
    @DisplayName("알림 수를 세는 호출이 느려도 뒤에 온 DM 푸시는 기다리지 않고 나간다")
    void 느린_알림_배지가_DM을_막지_않는다() {
        FakeSocketSession session = connect(1L);
        blockCounting(1L);
        // 실제 서버처럼 스레드 하나가 도착한 순서대로 받는다
        ExecutorService receiveThread = Executors.newSingleThreadExecutor();
        try {
            receiveThread.submit(() -> receive(PushMessage.notificationBadge(1L, null)));
            receiveThread.submit(() -> receive(
                    PushMessage.content(1L, objectMapper.createObjectNode().put("type", "chat-read"))));

            await().atMost(WAIT).untilAsserted(() -> assertThat(session.types()).containsExactly("chat-read"));
        } finally {
            release.countDown();
            receiveThread.shutdown();
        }
    }

    @Test
    @DisplayName("대기 중인 사람의 신호가 또 오면 합쳐서 한 번만 세고, 푸시 지연은 먼저 온 신호로 기록한다")
    void 대기_중인_신호는_합친다() throws InterruptedException {
        connect(9L);
        FakeSocketSession session = connect(1L);
        CountDownLatch counting = blockCounting(9L);
        when(badgeService.unreadNotifications(1L)).thenReturn(3L);
        receive(PushMessage.notificationBadge(9L, null));
        counting.await();

        receive(PushMessage.notificationBadge(1L, occurredAt));
        receive(PushMessage.notificationBadge(1L, occurredAt.plusNanos(1_000_000)));
        receive(PushMessage.notificationBadge(1L, null));
        release.countDown();

        await().atMost(WAIT).untilAsserted(() -> assertThat(received("sent")).isEqualTo(2));
        assertThat(received("merged")).isEqualTo(2);
        verify(badgeService).unreadNotifications(1L);
        assertThat(session.messages()).containsExactly(json("{\"type\":\"noti-badge\",\"count\":3}"));
        verify(deliveryMetrics).record(Stage.PUSHED, occurredAt);
        verifyNoMoreInteractions(deliveryMetrics);
    }

    @Test
    @DisplayName("세는 도중에 온 신호는 합치지 않고 한 번 더 세어 최신 숫자를 보낸다")
    void 세는_도중에_온_신호는_다시_센다() throws InterruptedException {
        FakeSocketSession session = connect(1L);
        CountDownLatch counting = new CountDownLatch(1);
        AtomicLong unread = new AtomicLong(1);
        when(badgeService.unreadNotifications(1L)).thenAnswer(invocation -> {
            long counted = unread.get();
            counting.countDown();
            release.await();
            return counted;
        });
        receive(PushMessage.notificationBadge(1L, null));
        counting.await();

        unread.set(2);
        receive(PushMessage.notificationBadge(1L, null));
        release.countDown();

        await().atMost(WAIT).untilAsserted(() -> assertThat(received("sent")).isEqualTo(2));
        assertThat(received("merged")).isZero();
        assertThat(session.messages()).containsExactly(
                json("{\"type\":\"noti-badge\",\"count\":1}"), json("{\"type\":\"noti-badge\",\"count\":2}"));
    }

    @Test
    @DisplayName("다른 사람의 신호는 합치지 않고 도착한 순서대로 센다")
    void 다른_사람의_신호는_순서대로_나간다() throws InterruptedException {
        List.of(9L, 1L, 2L, 3L).forEach(this::connect);
        CountDownLatch counting = blockCounting(9L);
        receive(PushMessage.notificationBadge(9L, null));
        counting.await();

        List.of(3L, 1L, 2L).forEach(userId -> receive(PushMessage.notificationBadge(userId, null)));
        release.countDown();

        await().atMost(WAIT).untilAsserted(() -> assertThat(received("sent")).isEqualTo(4));
        var order = inOrder(badgeService);
        order.verify(badgeService).unreadNotifications(3L);
        order.verify(badgeService).unreadNotifications(1L);
        order.verify(badgeService).unreadNotifications(2L);
        assertThat(received("merged")).isZero();
    }

    @Test
    @DisplayName("대기열이 가득 차면 넘치는 사람의 신호는 버리고, 그 사람의 다음 신호는 다시 나간다")
    void 대기열이_가득_차면_버린다() throws InterruptedException {
        long overflowing = PushSubscriber.BADGE_QUEUE_CAPACITY + 1;
        LongStream.rangeClosed(0, overflowing).forEach(this::connect);
        CountDownLatch counting = blockCounting(0L);
        receive(PushMessage.notificationBadge(0L, null));
        counting.await();   // 첫 신호는 세는 중이라 대기열에서 빠져 있다

        LongStream.rangeClosed(1, overflowing).forEach(userId -> receive(PushMessage.notificationBadge(userId, null)));
        assertThat(received("dropped")).isEqualTo(1);

        release.countDown();
        await().atMost(WAIT).untilAsserted(() ->
                assertThat(received("sent")).isEqualTo(PushSubscriber.BADGE_QUEUE_CAPACITY + 1));
        receive(PushMessage.notificationBadge(overflowing, null));

        await().atMost(WAIT).untilAsserted(() -> verify(badgeService).unreadNotifications(overflowing));
        assertThat(received("merged")).isZero();
    }

    @Test
    @DisplayName("신호가 대기열 용량보다 많아도 사람 수가 용량 이하면 버리지 않는다")
    void 사람_수가_용량_이하면_버리지_않는다() throws InterruptedException {
        LongStream.rangeClosed(0, PushSubscriber.BADGE_QUEUE_CAPACITY).forEach(this::connect);
        CountDownLatch counting = blockCounting(0L);
        receive(PushMessage.notificationBadge(0L, null));
        counting.await();

        for (int round = 0; round < 3; round++) {
            LongStream.rangeClosed(1, PushSubscriber.BADGE_QUEUE_CAPACITY)
                    .forEach(userId -> receive(PushMessage.notificationBadge(userId, null)));
        }

        assertThat(received("dropped")).isZero();
        assertThat(received("merged")).isEqualTo(2 * PushSubscriber.BADGE_QUEUE_CAPACITY);
    }

    @Test
    @DisplayName("DM 배지는 세지 않고 다시 세라는 신호만 보낸다")
    void DM_배지는_신호만_보낸다() {
        FakeSocketSession session = connect(1L);

        receive(PushMessage.chatBadge(1L));

        assertThat(session.messages()).containsExactly(json("{\"type\":\"chat-badge\"}"));
        verifyNoInteractions(badgeService, deliveryMetrics);
    }

    @Test
    @DisplayName("내용을 실은 푸시는 센 것 없이 내용 그대로 보낸다")
    void 내용_푸시는_그대로_보낸다() {
        FakeSocketSession session = connect(1L);
        String content = "{\"type\":\"chat-read\",\"roomId\":10}";

        receive(PushMessage.content(1L, json(content)));

        assertThat(session.messages()).containsExactly(json(content));
        verifyNoInteractions(badgeService);
    }

    /** 알림 수 세기를 release까지 붙잡는다. 돌려주는 래치는 세기가 시작되면 풀린다 */
    private CountDownLatch blockCounting(Long userId) {
        CountDownLatch counting = new CountDownLatch(1);
        when(badgeService.unreadNotifications(userId)).thenAnswer(invocation -> {
            counting.countDown();
            release.await();
            return 1L;
        });
        return counting;
    }

    private FakeSocketSession connect(Long userId) {
        return FakeSocketSession.connect(socketHandler, userId);
    }

    private long received(String result) {
        return (long) registry.get("push.receive").tag("result", result).counter().count();
    }

    private JsonNode json(String text) {
        try {
            return objectMapper.readTree(text);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void receive(PushMessage message) {
        try {
            subscriber.onMessage(new DefaultMessage(PushMessage.CHANNEL.getBytes(), objectMapper.writeValueAsBytes(message)), null);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
