package com.example.notification.config;

import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.notification.NotificationEventFormatException;
import com.example.messages.notification.NotificationTopic;
import java.time.Duration;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ContainerCustomizer;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.RetryListener;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

/**
 * 알림 소비자의 실패 처리: 같은 자리에서 몇 번 다시 시도하고, 그래도 안 되면 DLT로 보낸 뒤 다음 메시지로 넘어간다.
 * CommonErrorHandler 빈이 하나 있으면 Spring Boot가 기본 리스너 팩토리에 붙인다.
 *
 * 재시도 토픽(@RetryableTopic)을 쓰지 않고 같은 자리에서 막고 기다리는 이유: 알림은 같은 사람 안의 순서가 중요한데,
 * 재시도 토픽으로 빼면 그 사이에 뒤 메시지가 먼저 반영돼 순서가 바뀐다. 그리고 여기서 실패는 대개 DB 일시 오류라
 * 몇 초 안에 풀린다. 대신 재시도 중에는 같은 파티션의 다른 사람 알림이 기본값 기준 최대 약 7초(1+2+4) 늦어진다.
 *
 * 간격과 횟수는 속성으로 받는다. 테스트에서 짧게 줄이려는 것이고, 기본값은 1초 → 2초 → 4초, 3번 재시도다.
 */
@Configuration
public class NotificationConsumerConfig {

    @Bean
    public CommonErrorHandler notificationConsumerErrorHandler(
            KafkaTemplate<String, String> kafkaTemplate,
            NotificationDeliveryMetrics metrics,
            @Value("${notification.consumer.retry.initial-interval:1s}") Duration initialInterval,
            @Value("${notification.consumer.retry.max-retries:3}") int maxRetries) {
        // 목적지를 기본 이름 규칙(원래 토픽 + .DLT)에 맡기지 않고 상수와 원래 파티션 번호로 정한다
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaTemplate,
                (record, exception) -> new TopicPartition(NotificationTopic.DLT, record.partition()));

        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(maxRetries);
        backOff.setInitialInterval(initialInterval.toMillis());
        backOff.setMultiplier(2);

        DefaultErrorHandler errorHandler = new DefaultErrorHandler(recoverer, backOff);
        // JSON을 읽지 못하는 메시지는 다시 읽어도 같으므로 첫 실패에서 바로 DLT로 보낸다
        errorHandler.addNotRetryableExceptions(NotificationEventFormatException.class);
        errorHandler.setRetryListeners(new RetryListener() {
            @Override
            public void failedDelivery(ConsumerRecord<?, ?> record, Exception ex, int deliveryAttempt) {
                // 재시도 횟수는 세지 않는다. 이유는 deliveryAttemptHeaderCustomizer
            }

            @Override
            public void recovered(ConsumerRecord<?, ?> record, Exception ex) {
                metrics.deadLettered();
            }
        });
        return errorHandler;
    }

    /**
     * 시도 횟수를 메시지 헤더(DELIVERY_ATTEMPT)로 받게 한다. 소비자가 2 이상이면 재시도로 센다.
     * BackOff에서 다음 간격을 꺼낼 때 세면 안 된다. spring-kafka가 에러 핸들러를 만들 때 재시도 여부를 정하려고
     * 메시지가 없어도 간격을 한 번 꺼내 봐서, 앱을 띄우기만 해도 재시도가 1로 나온다.
     * RetryListener.failedDelivery도 안 된다. 마지막 시도의 실패와 재시도 안 하는 예외에도 불린다.
     * Spring Boot가 기본 리스너 팩토리에 ContainerCustomizer 빈을 붙여 준다.
     */
    @Bean
    public ContainerCustomizer<Object, Object, ConcurrentMessageListenerContainer<Object, Object>> deliveryAttemptHeaderCustomizer() {
        return container -> container.getContainerProperties().setDeliveryAttemptHeader(true);
    }
}
