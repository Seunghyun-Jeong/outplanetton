package com.example.dm.event;

import com.example.messages.logging.RequestId;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.MDC;

/** DM 앱의 Kafka 소비자가 같이 쓰는 요청 ID와 실패 로그 처리 */
@Slf4j
final class DmEventConsumption {

    private DmEventConsumption() {
    }

    static void consume(ConsumerRecord<String, String> record, Runnable apply) {
        try (MDC.MDCCloseable ignored = RequestId.putMdc(RequestId.read(record.headers()))) {
            try {
                apply.run();
            } catch (RuntimeException e) {
                // 에러 핸들러의 로그는 MDC를 비운 뒤에 찍히므로 요청 ID로 찾을 수 있게 여기서도 남긴다
                log.warn("이벤트를 반영하지 못했다: topic={}, partition={}, offset={}",
                        record.topic(), record.partition(), record.offset(), e);
                throw e;
            }
        }
    }
}
