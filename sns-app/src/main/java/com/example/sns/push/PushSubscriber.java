package com.example.sns.push;

import com.example.messages.push.PushMessage;
import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.notification.NotificationDeliveryMetrics.Stage;
import com.example.sns.push.PushMetrics.ReceiveResult;
import com.example.sns.exception.NotificationUnavailableException;
import com.example.sns.service.BadgeService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

/**
 * Redis에서 받은 푸시를 이 서버의 소켓으로 보낸다. 모든 서버가 같은 메시지를 받으므로,
 * 받는 사람의 세션이 이 서버에 있을 때만 일한다. 배지 숫자도 그때만 센다(없으면 쿼리가 나가지 않는다).
 *
 * 알림 배지는 알림 앱을 HTTP로 불러 세므로 따로 둔 스레드 하나에서 센다. 수신 스레드에서 세면 알림 앱이 느릴 때
 * 뒤에 온 DM 푸시까지 밀린다. 대기열이 가득 차면 버린다(푸시는 잃어도 되는 신호이고, 화면은 다시 받기로 맞춘다).
 *
 * 클라이언트가 받는 JSON 모양(type, count, message, roomId)은 여기와 ChatService의 content 호출이 정한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PushSubscriber implements MessageListener {

    static final int BADGE_QUEUE_CAPACITY = 1000;

    private final ObjectMapper objectMapper;
    private final PushSocketHandler socketHandler;
    private final BadgeService badgeService;
    private final NotificationDeliveryMetrics deliveryMetrics;
    private final PushMetrics metrics;

    /** 스레드가 하나라 알림 배지는 도착한 순서대로 나간다 */
    private final ExecutorService badgeExecutor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(BADGE_QUEUE_CAPACITY), runnable -> new Thread(runnable, "push-noti-badge"));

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
        switch (push.kind()) {
            case NOTIFICATION_BADGE -> countNotificationBadge(push);
            case CHAT_BADGE -> deliver(push,
                    () -> Map.of("type", "chat-badge", "count", badgeService.unreadChats(userId)));
            case CONTENT -> deliver(push, push::content);
        }
    }

    /** 세션이 있을 때만 대기열에 넣는다. 다른 서버 사람의 신호가 대기열을 채우지 않게 한다 */
    private void countNotificationBadge(PushMessage push) {
        Long userId = push.userId();
        if (!socketHandler.hasSession(userId)) {
            metrics.received(ReceiveResult.NO_SESSION);
            return;
        }
        try {
            badgeExecutor.execute(() -> {
                try {
                    deliver(push, () -> Map.of("type", "noti-badge", "count", badgeService.unreadNotifications(userId)));
                } catch (NotificationUnavailableException e) {
                    log.warn("알림 수를 세지 못해 배지 푸시를 보내지 않는다(userId={}): {}", userId, e.getCause().toString());
                }
            });
        } catch (RejectedExecutionException e) {
            metrics.received(ReceiveResult.DROPPED);
        }
    }

    private void deliver(PushMessage push, Supplier<?> payload) {
        if (!socketHandler.deliverLocal(push.userId(), payload)) {
            metrics.received(ReceiveResult.NO_SESSION);
            return;
        }
        metrics.received(ReceiveResult.SENT);
        metrics.delivered(Duration.between(push.publishedAt(), Instant.now()));
        if (push.occurredAt() != null) {
            deliveryMetrics.record(Stage.PUSHED, push.occurredAt());
        }
    }

    @PreDestroy
    void stop() {
        badgeExecutor.shutdownNow();
    }
}
