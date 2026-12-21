package com.example.sns.push;

import com.example.sns.config.PushSocketHandler;
import com.example.sns.event.NotificationDeliveryMetrics;
import com.example.sns.event.NotificationDeliveryMetrics.Stage;
import com.example.sns.push.PushMetrics.ReceiveResult;
import com.example.sns.service.BadgeService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

/**
 * Redis에서 받은 푸시를 이 서버의 소켓으로 보낸다. 모든 서버가 같은 메시지를 받으므로,
 * 받는 사람의 세션이 이 서버에 있을 때만 일한다. 배지 숫자도 그때만 센다(없으면 쿼리가 나가지 않는다).
 *
 * 클라이언트가 받는 JSON 모양(type, count, message, roomId)은 여기와 ChatService의 content 호출이 정한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PushSubscriber implements MessageListener {

    private final ObjectMapper objectMapper;
    private final PushSocketHandler socketHandler;
    private final BadgeService badgeService;
    private final NotificationDeliveryMetrics deliveryMetrics;
    private final PushMetrics metrics;

    @Override
    public void onMessage(Message message, byte[] pattern) {
        PushMessage push;
        try {
            push = objectMapper.readValue(message.getBody(), PushMessage.class);
        } catch (IOException e) {
            log.warn("읽을 수 없는 푸시 메시지를 버린다: {}", e.toString());
            return;
        }

        Long userId = push.userId();
        boolean sent = switch (push.kind()) {
            case NOTIFICATION_BADGE -> socketHandler.deliverLocal(userId,
                    () -> Map.of("type", "noti-badge", "count", badgeService.unreadNotifications(userId)));
            case CHAT_BADGE -> socketHandler.deliverLocal(userId,
                    () -> Map.of("type", "chat-badge", "count", badgeService.unreadChats(userId)));
            case CONTENT -> socketHandler.deliverLocal(userId, push::content);
        };

        if (!sent) {
            metrics.received(ReceiveResult.NO_SESSION);
            return;
        }
        metrics.received(ReceiveResult.SENT);
        metrics.delivered(Duration.between(push.publishedAt(), Instant.now()));
        if (push.occurredAt() != null) {
            deliveryMetrics.record(Stage.PUSHED, push.occurredAt());
        }
    }
}
