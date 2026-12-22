package com.example.sns.event;

import com.example.messages.json.EventJson;
import com.example.messages.member.MemberEvent;
import com.example.messages.member.MemberTopic;
import com.example.sns.service.DmMemberService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Kafka에서 회원 이벤트를 받아 DM 회원 사본에 반영한다. 사본을 바꾸는 경로는 이것 하나다.
 * 실패 처리는 config/DmConsumerConfig의 에러 핸들러가 맡아, 이 클래스는 예외를 잡지 않는다.
 */
@Component
@RequiredArgsConstructor
public class DmMemberEventConsumer {

    private final DmMemberService dmMemberService;
    private final EventJson eventJson;

    @KafkaListener(topics = MemberTopic.NAME, groupId = "sns-dm-member")
    public void consume(String payload) {
        dmMemberService.apply(eventJson.read(payload, MemberEvent.class));
    }
}
