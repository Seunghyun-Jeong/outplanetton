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
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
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
 * 받는 사람의 세션이 이 서버에 있을 때만 일한다. 알림 배지 숫자도 그때만 센다(없으면 알림 앱을 부르지 않는다).
 *
 * 알림 배지는 알림 앱을 HTTP로 불러 세므로 따로 둔 스레드 하나에서 센다. 수신 스레드에서 세면 알림 앱이 느릴 때
 * 뒤에 온 DM 푸시까지 밀린다. 신호에는 숫자가 없고 셀 때의 값을 보내므로, 같은 사람의 신호가 대기 중이면 하나로 합친다.
 * 그래서 대기열은 접속한 사람 수를 넘지 않고, 푸시 수는 알림 수보다 적을 수 있다. 그래도 가득 차면 버린다
 * (푸시는 잃어도 되는 신호이고, 화면은 다시 받기로 맞춘다).
 *
 * 클라이언트가 받는 JSON 모양(type, count, message, roomId)은 여기와 DM 앱 ChatService의 content 호출이 정한다.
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

    /** 배지 대기열에 있고 아직 세기 시작하지 않은 사람 */
    private final Set<Long> waitingBadges = ConcurrentHashMap.newKeySet();

    @Override
    public void onMessage(Message message, byte[] pattern) {
        PushMessage push;
        try {
            push = objectMapper.readValue(message.getBody(), PushMessage.class);
        } catch (IOException e) {
            log.warn("읽을 수 없는 푸시 메시지를 버린다: {}", e.toString());
            return;
        }

        switch (push.kind()) {
            case NOTIFICATION_BADGE -> countNotificationBadge(push);
            // DM 수는 DM 앱이 세므로 신호만 넘기고 브라우저가 묻는다. 본 앱은 DM 앱을 부르지 않는다
            case CHAT_BADGE -> deliver(push, () -> Map.of("type", "chat-badge"));
            case CONTENT -> deliver(push, push::content);
            case CLOSE_SOCKETS -> metrics.received(socketHandler.closeLocal(push.userId())
                    ? ReceiveResult.SENT : ReceiveResult.NO_SESSION);
        }
    }

    /** 세션이 있을 때만 대기열에 넣는다. 다른 서버 사람의 신호가 대기열을 채우지 않게 한다 */
    private void countNotificationBadge(PushMessage push) {
        Long userId = push.userId();
        if (!socketHandler.hasSession(userId)) {
            metrics.received(ReceiveResult.NO_SESSION);
            return;
        }
        // 합쳐진 신호의 푸시 지연은 기록하지 않는다. 먼저 와서 가장 오래 기다린 신호의 시각 하나만 남긴다
        if (!waitingBadges.add(userId)) {
            metrics.received(ReceiveResult.MERGED);
            return;
        }
        try {
            badgeExecutor.execute(() -> {
                // 세기 전에 지운다. 세는 도중에 온 신호가 합쳐지면 그 알림이 빠진 숫자로 끝난다.
                // 신호는 커밋 뒤에 오므로, 지우기 전에 합쳐진 알림은 뒤이은 조회에 보인다
                waitingBadges.remove(userId);
                try {
                    deliver(push, () -> Map.of("type", "noti-badge", "count", badgeService.unreadNotifications(userId)));
                } catch (NotificationUnavailableException e) {
                    log.warn("알림 수를 세지 못해 배지 푸시를 보내지 않는다(userId={}): {}", userId, e.getCause().toString());
                }
            });
        } catch (RejectedExecutionException e) {
            // 남겨 두면 이 사람의 다음 신호가 모두 합쳐져 배지를 다시 받지 못한다
            waitingBadges.remove(userId);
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
