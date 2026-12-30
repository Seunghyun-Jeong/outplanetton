package com.example.messages.kafka;

import com.example.messages.json.EventFormatException;
import java.time.Duration;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

/**
 * 소비자의 실패 처리: 같은 자리에서 몇 번 다시 시도하고, 그래도 안 되면 DLT로 보낸 뒤 다음 메시지로 넘어간다.
 * 알림 소비자와 DM의 사본 소비자가 같이 쓴다.
 *
 * 재시도 토픽(@RetryableTopic)을 쓰지 않고 같은 자리에서 막고 기다리는 이유: 두 소비자 모두 같은 키 안의 순서가 중요한데,
 * 재시도 토픽으로 빼면 그 사이에 뒤 메시지가 먼저 반영돼 순서가 바뀐다. 그리고 여기서 실패는 대개 DB 일시 오류라
 * 몇 초 안에 풀린다. 대신 재시도 중에는 같은 파티션의 다른 키가 기본값 기준 최대 약 7초(1+2+4) 늦어진다.
 */
public final class ConsumerErrorHandlers {

    /** 기본값은 1초 → 2초 → 4초, 3번 재시도다 */
    public static final String DEFAULT_INITIAL_INTERVAL = "1s";
    public static final String DEFAULT_MAX_RETRIES = "3";

    private ConsumerErrorHandlers() {
    }

    /**
     * 토픽이 여럿인 앱용. 재시도 간격과 횟수는 기본값이다.
     *
     * @param deadLetterTopics 원래 토픽 → DLT. 여기 없는 토픽의 메시지는 다른 곳으로 보내지 않고 실패로 남긴다
     */
    public static DefaultErrorHandler retryThenDeadLetter(KafkaOperations<?, ?> kafka,
                                                          Map<String, String> deadLetterTopics) {
        return create(kafka, topic -> {
            String deadLetterTopic = deadLetterTopics.get(topic);
            if (deadLetterTopic == null) {
                throw new IllegalStateException("DLT를 정하지 않은 토픽이다: " + topic);
            }
            return deadLetterTopic;
        }, DurationStyle.detectAndParse(DEFAULT_INITIAL_INTERVAL), Integer.parseInt(DEFAULT_MAX_RETRIES));
    }

    public static DefaultErrorHandler retryThenDeadLetter(KafkaOperations<?, ?> kafka, String deadLetterTopic,
                                                          Duration initialInterval, int maxRetries) {
        return create(kafka, topic -> deadLetterTopic, initialInterval, maxRetries);
    }

    private static DefaultErrorHandler create(KafkaOperations<?, ?> kafka, UnaryOperator<String> deadLetterTopicOf,
                                              Duration initialInterval, int maxRetries) {
        // 목적지를 기본 이름 규칙(원래 토픽 + .DLT)에 맡기지 않고 상수와 원래 파티션 번호로 정한다
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafka,
                (record, exception) -> new TopicPartition(deadLetterTopicOf.apply(record.topic()), record.partition()));

        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(maxRetries);
        backOff.setInitialInterval(initialInterval.toMillis());
        backOff.setMultiplier(2);

        DefaultErrorHandler errorHandler = new DefaultErrorHandler(recoverer, backOff);
        // JSON을 읽지 못하는 메시지는 다시 읽어도 같으므로 첫 실패에서 바로 DLT로 보낸다
        errorHandler.addNotRetryableExceptions(EventFormatException.class);
        return errorHandler;
    }
}
