package com.example.dm.event;

import com.example.messages.json.EventJson;
import com.example.messages.logging.RequestId;
import com.example.messages.member.MemberEvent;
import com.example.messages.member.MemberTopic;
import com.example.dm.service.DmMemberService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Kafka에서 회원 이벤트를 받아 DM 회원 사본에 반영한다. 사본을 바꾸는 경로는 이것 하나다.
 * 실패 처리는 config/DmConsumerConfig의 에러 핸들러가 맡는다. 이 클래스는 예외를 로그에 남기고 그대로 던진다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DmMemberEventConsumer {

    private final DmMemberService dmMemberService;
    private final EventJson eventJson;

    @KafkaListener(topics = MemberTopic.NAME, groupId = "sns-dm-member")
    public void consume(ConsumerRecord<String, String> record) {
        try (MDC.MDCCloseable ignored = RequestId.putMdc(RequestId.read(record.headers()))) {
            try {
                MemberEvent event = eventJson.read(record.value(), MemberEvent.class);
                boolean changed = dmMemberService.apply(event);
                log.info("회원 이벤트 처리: eventId={}, 종류={}, 결과={}", event.eventId(),
                        event.withdrawn() ? "탈퇴" : "회원 정보",
                        changed ? "반영" : "넘김(이미 반영했거나 더 오래된 이벤트)");
            } catch (RuntimeException e) {
                // 에러 핸들러의 로그는 MDC를 비운 뒤에 찍히므로 요청 ID로 찾을 수 있게 여기서도 남긴다
                log.warn("회원 이벤트를 반영하지 못했다: partition={}, offset={}", record.partition(), record.offset(), e);
                throw e;
            }
        }
    }
}
