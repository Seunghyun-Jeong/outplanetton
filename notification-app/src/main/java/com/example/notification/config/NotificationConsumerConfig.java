package com.example.notification.config;

import com.example.messages.kafka.ConsumerErrorHandlers;
import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.notification.NotificationTopic;
import java.time.Duration;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.RetryListener;

/**
 * 알림 소비자의 실패 처리. 재시도와 DLT 정책은 ConsumerErrorHandlers에 있고, 여기서는 알림 DLT와 메트릭을 붙인다.
 * CommonErrorHandler 빈이 하나 있으면 Spring Boot가 기본 리스너 팩토리에 붙인다.
 *
 * 간격과 횟수는 속성으로 받는다. 테스트에서 짧게 줄이려는 것이다.
 */
@Configuration
public class NotificationConsumerConfig {

    @Bean
    public CommonErrorHandler notificationConsumerErrorHandler(
            KafkaTemplate<String, String> kafkaTemplate,
            NotificationDeliveryMetrics metrics,
            @Value("${notification.consumer.retry.initial-interval:" + ConsumerErrorHandlers.DEFAULT_INITIAL_INTERVAL + "}")
            Duration initialInterval,
            @Value("${notification.consumer.retry.max-retries:" + ConsumerErrorHandlers.DEFAULT_MAX_RETRIES + "}")
            int maxRetries) {
        DefaultErrorHandler errorHandler = ConsumerErrorHandlers.retryThenDeadLetter(
                kafkaTemplate, NotificationTopic.DLT, initialInterval, maxRetries);
        errorHandler.setRetryListeners(new RetryListener() {
            @Override
            public void failedDelivery(ConsumerRecord<?, ?> record, Exception ex, int deliveryAttempt) {
                // 재시도 횟수는 여기서 세지 않는다. 이유는 NotificationEventConsumer.failedOffsets
            }

            @Override
            public void recovered(ConsumerRecord<?, ?> record, Exception ex) {
                metrics.deadLettered();
            }
        });
        return errorHandler;
    }
}
