package com.example.sns.push;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/** 서버마다 푸시 채널을 구독한다 */
@Configuration
public class PushRedisConfig {

    @Bean
    public RedisMessageListenerContainer pushListenerContainer(RedisConnectionFactory connectionFactory,
                                                               PushSubscriber subscriber, MeterRegistry registry) {
        RedisMessageListenerContainer container = new PushListenerContainer(connectionFactory, subscriber);
        Gauge.builder(PushMetrics.SUBSCRIBED_NAME, container, c -> c.isListening() ? 1 : 0)
                .description("이 서버가 푸시 채널을 구독 중이면 1, 아니면 0. Redis가 멈추면 0이 된다")
                .register(registry);
        return container;
    }
}
