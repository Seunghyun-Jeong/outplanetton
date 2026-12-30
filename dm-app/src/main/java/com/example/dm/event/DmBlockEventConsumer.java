package com.example.dm.event;

import com.example.dm.service.DmBlockService;
import com.example.messages.block.BlockEvent;
import com.example.messages.block.BlockTopic;
import com.example.messages.json.EventJson;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Kafka에서 차단 이벤트를 받아 DM 차단 사본에 반영한다. 실패 처리는 config/DmConsumerConfig의 에러 핸들러가 맡는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DmBlockEventConsumer {

    private final DmBlockService dmBlockService;
    private final EventJson eventJson;

    @KafkaListener(topics = BlockTopic.NAME, groupId = "sns-dm-block")
    public void consume(ConsumerRecord<String, String> record) {
        DmEventConsumption.consume(record, () -> {
            BlockEvent event = eventJson.read(record.value(), BlockEvent.class);
            boolean changed = dmBlockService.apply(event);
            log.info("차단 이벤트 처리: eventId={}, 종류={}, 결과={}", event.eventId(),
                    event.blocked() ? "차단" : "해제",
                    changed ? "반영" : "넘김(이미 반영했거나 더 오래된 이벤트, 또는 탈퇴한 회원)");
        });
    }
}
