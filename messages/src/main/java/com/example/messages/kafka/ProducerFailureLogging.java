package com.example.messages.kafka;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.support.LoggingProducerListener;
import org.springframework.kafka.support.ProducerListener;

/**
 * Kafka 전송 실패 로그에서 메시지 내용을 뺀다. 기본값은 키와 값의 앞부분을 찍는데 회원 이벤트에는 닉네임이 있고,
 * 로그는 수집돼 14일 남는다. 회원 이벤트를 보내는 본 앱과 DM 앱(DLT)이 @Import로 등록한다.
 */
@Configuration(proxyBeanMethods = false)
public class ProducerFailureLogging {

    @Bean
    ProducerListener<Object, Object> producerListener() {
        LoggingProducerListener<Object, Object> listener = new LoggingProducerListener<>();
        listener.setIncludeContents(false);
        return listener;
    }
}
