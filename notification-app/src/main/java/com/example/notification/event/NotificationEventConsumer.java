package com.example.notification.event;

import com.example.messages.json.EventJson;
import com.example.messages.logging.RequestId;
import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.notification.NotificationDeliveryMetrics.ConsumeResult;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationTopic;
import com.example.notification.service.NotificationService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.listener.BatchListenerFailedException;
import org.springframework.stereotype.Component;

/**
 * Kafka에서 알림 이벤트를 받아 반영한다. 알림을 실제로 만들고 지우는 경로는 이것 하나다.
 *
 * 같은 받는 사람의 이벤트는 같은 파티션에 들어오고, 한 파티션은 소비자 하나가 차례대로 읽으므로 순서가 지켜진다.
 * 서버가 여러 대면 같은 groupId의 소비자끼리 파티션을 나눠 맡는다. groupId는 본 앱이 소비하던 때의 값 그대로라,
 * 앱을 나눠 배포하는 순간 Kafka에 남아 있던 이벤트를 이어서 읽는다. 릴레이와 달리 ShedLock이 필요 없다.
 *
 * 이벤트마다 결과를 한 줄 남기고, 그 줄에는 그 이벤트를 만든 요청의 ID(Kafka 헤더)를 붙인다. 이벤트 내용은 남기지 않는다.
 *
 * 받은 배치는 한 트랜잭션으로 반영한다(applyAll). 실패하면 통째로 롤백되므로 앞에서부터 한 건씩 다시 반영해
 * 문제인 건을 찾고 BatchListenerFailedException으로 알린다. 그러면 에러 핸들러가 앞 건의 오프셋은 커밋하고 그 건부터
 * 다시 받아, 끝내 안 되면 그 건만 DLT로 보낸다. 다른 예외를 던지면 배치 전체를 재시도하고 전부 DLT로 보낸다.
 * 재시도와 DLT 설정은 config/NotificationConsumerConfig에 있다.
 *
 * 오프셋(어디까지 읽었는지)은 Spring이 반영을 마친 뒤에 커밋한다. 반영 도중 서버가 죽으면 그 메시지를 다시 받는다.
 * 그래서 같은 이벤트가 두 번 올 수 있고, NotificationService.apply가 eventId로 걸러 낸다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationEventConsumer {

    private final NotificationService notificationService;
    private final EventJson eventJson;
    private final NotificationDeliveryMetrics deliveryMetrics;

    /**
     * 파티션별로 마지막에 실패한 오프셋. 그 건을 다시 받으면 재시도로 센다.
     * 배치 리스너에는 시도 횟수 헤더(DELIVERY_ATTEMPT)가 오지 않아서 직접 기억한다.
     * RetryListener.failedDelivery로 세면 안 된다. 마지막 시도의 실패와 재시도 안 하는 예외에도 불린다.
     */
    private final Map<TopicPartition, Long> failedOffsets = new ConcurrentHashMap<>();

    @KafkaListener(topics = NotificationTopic.NAME, groupId = "sns-notification")
    public void consume(List<ConsumerRecord<String, String>> records) {
        // 한 건이면 배치 반영이 실패했을 때 같은 일을 두 번 하게 되므로 바로 건별로 반영한다
        if (records.size() > 1) {
            try {
                List<NotificationEvent> events = records.stream().map(this::read).toList();
                List<Optional<ConsumeResult>> results = notificationService.applyAll(events);
                records.forEach(this::countRetry);
                for (int i = 0; i < records.size(); i++) {
                    try (MDC.MDCCloseable ignored = putMdc(records.get(i))) {
                        logResult(events.get(i), results.get(i));
                    }
                }
                return;
            } catch (RuntimeException e) {
                log.warn("알림 이벤트 {}건의 배치 반영에 실패해 한 건씩 다시 반영한다: {}", records.size(), e.toString());
            }
        }
        for (ConsumerRecord<String, String> record : records) {
            countRetry(record);
            try (MDC.MDCCloseable ignored = putMdc(record)) {
                try {
                    NotificationEvent event = read(record);
                    logResult(event, notificationService.apply(event));
                } catch (RuntimeException e) {
                    failedOffsets.put(partitionOf(record), record.offset());
                    // 에러 핸들러의 로그는 MDC를 비운 뒤에 찍히므로 요청 ID로 찾을 수 있게 여기서도 남긴다
                    log.warn("알림 이벤트를 반영하지 못했다: partition={}, offset={}", record.partition(), record.offset(), e);
                    // DLT의 예외 메시지 헤더에는 이 메시지만 남으므로 원인을 붙인다
                    throw new BatchListenerFailedException("알림 이벤트를 반영하지 못했다: " + e.getMessage(), e, record);
                }
            }
        }
    }

    private static MDC.MDCCloseable putMdc(ConsumerRecord<String, String> record) {
        return RequestId.putMdc(RequestId.read(record.headers()));
    }

    private static void logResult(NotificationEvent event, Optional<ConsumeResult> skipped) {
        String kind = switch (event.action()) {
            case CREATE, CANCEL -> event.action() + " " + event.type();
            case TARGET_DELETED -> event.action() + " " + event.deletedTarget().kind();
            case ACTOR_BLOCKED -> event.action().name();
        };
        String result = skipped.map(reason -> "넘김(" + switch (reason) {
            case DUPLICATE -> "이미 처리한 이벤트";
            case STALE -> "더 최근 행동이 이미 반영됨";
            case SKIPPED -> "대상이 삭제됨";
        } + ")").orElse("반영");
        log.info("알림 이벤트 처리: eventId={}, 종류={}, 결과={}", event.eventId(), kind, result);
    }

    private NotificationEvent read(ConsumerRecord<String, String> record) {
        return eventJson.read(record.value(), NotificationEvent.class);
    }

    private void countRetry(ConsumerRecord<String, String> record) {
        if (failedOffsets.remove(partitionOf(record), record.offset())) {
            deliveryMetrics.retried();
        }
    }

    private static TopicPartition partitionOf(ConsumerRecord<String, String> record) {
        return new TopicPartition(record.topic(), record.partition());
    }
}
