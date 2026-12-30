package com.example.dm.config;

import com.example.messages.block.BlockTopic;
import com.example.messages.kafka.ConsumerErrorHandlers;
import com.example.messages.member.MemberTopic;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;

/**
 * DM 앱 Kafka 소비자(회원 사본, 차단 사본)의 실패 처리. CommonErrorHandler 빈이 하나 있으면 Spring Boot가 기본 리스너
 * 팩토리에 붙인다. 받은 토픽의 DLT로 보낸다.
 */
@Configuration
public class DmConsumerConfig {

    @Bean
    public CommonErrorHandler dmConsumerErrorHandler(KafkaTemplate<String, String> kafkaTemplate) {
        return ConsumerErrorHandlers.retryThenDeadLetter(kafkaTemplate,
                Map.of(MemberTopic.NAME, MemberTopic.DLT, BlockTopic.NAME, BlockTopic.DLT));
    }
}
