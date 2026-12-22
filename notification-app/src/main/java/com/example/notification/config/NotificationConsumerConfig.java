package com.example.notification.config;

import com.example.messages.kafka.ConsumerErrorHandlers;
import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.notification.NotificationTopic;
import java.time.Duration;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ContainerCustomizer;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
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
