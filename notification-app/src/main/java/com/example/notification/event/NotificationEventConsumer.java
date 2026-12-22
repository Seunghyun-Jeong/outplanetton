package com.example.notification.event;

import com.example.messages.json.EventJson;
import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationTopic;
import com.example.notification.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

/**
 * Kafka에서 알림 이벤트를 받아 반영한다. 알림을 실제로 만들고 지우는 경로는 이것 하나다.
 *
 * 같은 받는 사람의 이벤트는 같은 파티션에 들어오고, 한 파티션은 소비자 하나가 차례대로 읽으므로 순서가 지켜진다.
 * 서버가 여러 대면 같은 groupId의 소비자끼리 파티션을 나눠 맡는다. groupId는 본 앱이 소비하던 때의 값 그대로라,
 * 앱을 나눠 배포하는 순간 Kafka에 남아 있던 이벤트를 이어서 읽는다. 릴레이와 달리 ShedLock이 필요 없다.
 *
 * 오프셋(어디까지 읽었는지)은 Spring이 반영을 마친 뒤에 커밋한다. 반영 도중 서버가 죽으면 그 메시지를 다시 받는다.
 * 그래서 같은 이벤트가 두 번 올 수 있고, NotificationService.apply가 eventId로 걸러 낸다.
 *
 * 반영이 실패했을 때의 재시도와 DLT는 config/NotificationConsumerConfig의 에러 핸들러가 맡는다. 이 클래스는 예외를 잡지 않는다.
 */
@Component
@RequiredArgsConstructor
public class NotificationEventConsumer {

    private final NotificationService notificationService;
    private final EventJson eventJson;
    private final NotificationDeliveryMetrics deliveryMetrics;

    @KafkaListener(topics = NotificationTopic.NAME, groupId = "sns-notification")
    public void consume(String payload, @Header(KafkaHeaders.DELIVERY_ATTEMPT) int deliveryAttempt) {
        if (deliveryAttempt >= 2) {
            deliveryMetrics.retried();
        }
        notificationService.apply(eventJson.read(payload, NotificationEvent.class));
    }
}
