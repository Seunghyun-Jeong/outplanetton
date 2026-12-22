package com.example.messages.push;

import com.example.messages.push.PushPublishMetrics.PublishResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 모든 실시간 푸시의 입구. 서비스 코드는 소켓을 직접 건드리지 않고 이것만 부른다.
 * 받는 사람이 어느 서버에 접속해 있는지 모르므로 Redis 채널로 발행하고, 받은 서버들이 알아서 가려 보낸다(본 앱의 PushSubscriber).
 * 본 앱과 알림 앱이 모두 발행하므로 여기 두고 각자 @Import로 등록한다.
 *
 * 트랜잭션 안에서 부르면 커밋 뒤에 발행한다. 받는 서버가 배지를 다시 셀 때 커밋되기 전 데이터는 보이지 않기 때문이다.
 * 롤백되면 발행하지 않는다. 트랜잭션이 없으면 바로 발행한다. 이 판단은 호출하는 곳마다 두지 않고 여기 한 곳에만 둔다.
 *
 * 푸시는 잃어도 되는 신호다. 발행이 실패해도 요청이나 Kafka 소비를 실패시키지 않고 경고 로그와 메트릭만 남긴다.
 * 놓친 숫자는 재연결 때 다시 받기와 페이지 헤더의 숫자로 맞춰진다.
 */
@Slf4j
@RequiredArgsConstructor
public class PushPublisher {

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final PushPublishMetrics metrics;

    /** 알림 배지를 다시 세어 보내라는 신호. occurredAt은 알림이 생겨서 보낼 때만 넘기고, 알림이 지워져서 보낼 때는 null */
    public void notificationBadge(Long userId, LocalDateTime occurredAt) {
        publish(PushMessage.notificationBadge(userId, occurredAt));
    }

    public void chatBadge(Long userId) {
        publish(PushMessage.chatBadge(userId));
    }

    /** 내용을 그대로 클라이언트에게 보낸다. payload가 곧 소켓으로 나가는 JSON이다 */
    public void content(Long userId, Object payload) {
        publish(PushMessage.content(userId, objectMapper.valueToTree(payload)));
    }

    private void publish(PushMessage message) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            send(message);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                send(message);
            }
        });
    }

    private void send(PushMessage message) {
        try {
            redis.convertAndSend(PushMessage.CHANNEL, objectMapper.writeValueAsString(message));
            metrics.published(PublishResult.OK);
        } catch (Exception e) {
            metrics.published(PublishResult.FAILED);
            log.warn("푸시를 발행하지 못했다(userId={}, kind={}): {}", message.userId(), message.kind(), e.toString());
        }
    }
}
