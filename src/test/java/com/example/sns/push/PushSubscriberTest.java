package com.example.sns.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.sns.config.PushSocketHandler;
import com.example.sns.event.NotificationDeliveryMetrics;
import com.example.sns.event.NotificationDeliveryMetrics.Stage;
import com.example.sns.service.BadgeService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * 받은 서버가 하는 일: 이 서버에 세션이 있을 때만 배지를 세서 보내고, 알림 푸시 지연은 실제로 보냈을 때만 기록한다.
 */
class PushSubscriberTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final PushSocketHandler socketHandler = new PushSocketHandler(objectMapper);
    private final BadgeService badgeService = mock(BadgeService.class);
    private final NotificationDeliveryMetrics deliveryMetrics = mock(NotificationDeliveryMetrics.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final PushSubscriber subscriber = new PushSubscriber(
            objectMapper, socketHandler, badgeService, deliveryMetrics, new PushMetrics(registry, socketHandler));
    private final LocalDateTime occurredAt = LocalDateTime.now().minusNanos(5_000_000);

    @Test
    @DisplayName("세션이 있으면 알림 배지를 세서 보내고 푸시 지연을 기록한다")
    void 세션이_있으면_세서_보낸다() throws Exception {
        List<String> received = connect(1L);
        when(badgeService.unreadNotifications(1L)).thenReturn(3L);

        receive(PushMessage.notificationBadge(1L, occurredAt));

        assertThat(objectMapper.readTree(received.get(0))).isEqualTo(objectMapper.readTree("{\"type\":\"noti-badge\",\"count\":3}"));
        verify(deliveryMetrics).record(Stage.PUSHED, occurredAt);
        assertThat(count("push.receive", "result", "sent")).isEqualTo(1);
        assertThat(registry.get("push.delivery.latency").timer().count()).isEqualTo(1);
    }

    @Test
    @DisplayName("이 서버에 세션이 없으면 배지를 세지 않고 푸시 지연도 기록하지 않는다")
    void 세션이_없으면_세지_않는다() {
        receive(PushMessage.notificationBadge(1L, occurredAt));

        verifyNoInteractions(badgeService);
        verify(deliveryMetrics, never()).record(Stage.PUSHED, occurredAt);
        assertThat(count("push.receive", "result", "no_session")).isEqualTo(1);
        assertThat(registry.get("push.delivery.latency").timer().count()).isZero();
    }

    @Test
    @DisplayName("알림이 생긴 시각이 없는 신호(알림 취소)는 보내도 푸시 지연을 기록하지 않는다")
    void 취소는_푸시_지연을_기록하지_않는다() {
        List<String> received = connect(1L);
        when(badgeService.unreadNotifications(1L)).thenReturn(0L);

        receive(PushMessage.notificationBadge(1L, null));

        assertThat(received).hasSize(1);
        verifyNoInteractions(deliveryMetrics);
    }

    @Test
    @DisplayName("DM 배지 신호는 DM 안 읽은 수를 세서 보낸다")
    void DM_배지를_세서_보낸다() throws Exception {
        List<String> received = connect(1L);
        when(badgeService.unreadChats(1L)).thenReturn(2L);

        receive(PushMessage.chatBadge(1L));

        assertThat(objectMapper.readTree(received.get(0))).isEqualTo(objectMapper.readTree("{\"type\":\"chat-badge\",\"count\":2}"));
        verifyNoInteractions(deliveryMetrics);
    }

    @Test
    @DisplayName("내용을 실은 푸시는 센 것 없이 내용 그대로 보낸다")
    void 내용_푸시는_그대로_보낸다() throws Exception {
        List<String> received = connect(1L);
        String json = "{\"type\":\"chat-read\",\"roomId\":10}";

        receive(PushMessage.content(1L, objectMapper.readTree(json)));

        assertThat(objectMapper.readTree(received.get(0))).isEqualTo(objectMapper.readTree(json));
        verifyNoInteractions(badgeService);
    }

    private long count(String name, String tag, String value) {
        return (long) registry.get(name).tag(tag, value).counter().count();
    }

    private void receive(PushMessage message) {
        try {
            subscriber.onMessage(new DefaultMessage(PushMessage.CHANNEL.getBytes(), objectMapper.writeValueAsBytes(message)), null);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 이 서버에 userId의 세션을 하나 붙이고, 그 세션으로 나간 메시지 목록을 돌려준다 */
    private List<String> connect(Long userId) {
        List<String> received = new ArrayList<>();
        WebSocketSession session = mock(WebSocketSession.class);
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("userId", userId);
        when(session.getAttributes()).thenReturn(attributes);
        when(session.isOpen()).thenReturn(true);
        try {
            doAnswer(inv -> {
                received.add(((TextMessage) inv.getArgument(0)).getPayload());
                return null;
            }).when(session).sendMessage(any(TextMessage.class));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        socketHandler.afterConnectionEstablished(session);
        return received;
    }
}
