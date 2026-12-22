package com.example.sns.config;

import com.example.messages.kafka.ConsumerErrorHandlers;
import com.example.messages.member.MemberTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;

/**
 * DM 회원 사본 소비자의 실패 처리. CommonErrorHandler 빈이 하나 있으면 Spring Boot가 기본 리스너 팩토리에 붙인다.
 * 본 앱의 Kafka 소비자는 이것 하나다.
 */
@Configuration
public class DmConsumerConfig {

    @Bean
    public CommonErrorHandler dmMemberConsumerErrorHandler(KafkaTemplate<String, String> kafkaTemplate) {
        return ConsumerErrorHandlers.retryThenDeadLetter(kafkaTemplate, MemberTopic.DLT);
    }
}
