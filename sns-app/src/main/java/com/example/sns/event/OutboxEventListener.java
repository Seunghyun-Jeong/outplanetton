package com.example.sns.event;

import com.example.messages.block.BlockEvent;
import com.example.messages.block.BlockTopic;
import com.example.messages.json.EventJson;
import com.example.messages.logging.RequestId;
import com.example.messages.member.MemberEvent;
import com.example.messages.member.MemberTopic;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationTopic;
import com.example.sns.entity.Outbox;
import com.example.sns.repository.OutboxRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 좋아요, 댓글, 팔로우, 삭제, 차단이 발행한 알림 이벤트, UserService의 회원 이벤트, UserBlockService의 차단 이벤트를 같은 트랜잭션에서 Outbox에 적는다.
 * 반영은 여기서 하지 않는다. OutboxRelay가 Kafka로 보내고 알림 앱의 NotificationEventConsumer와 DM의
 * DmMemberEventConsumer, DmBlockEventConsumer가 반영한다.
 *
 * 같은 트랜잭션이어야 하는 이유: 좋아요와 Outbox 행이 함께 커밋되거나 함께 롤백돼야
 * "좋아요는 남았는데 알림은 영영 안 온다"가 생기지 않는다.
 * @EventListener는 발행한 자리에서 바로, 같은 트랜잭션으로 실행된다.
 *
 * MANDATORY: 트랜잭션 밖에서 발행하면 묶을 트랜잭션이 없다. 그때는 조용히 따로 저장하지 않고
 * 예외로 드러낸다. @TransactionalEventListener(BEFORE_COMMIT)를 쓰지 않은 이유도 같다.
 * 그쪽은 트랜잭션이 없으면 리스너가 불리지 않아 이벤트가 소리 없이 사라진다.
 *
 * 글, 댓글, 회원 삭제의 삭제 이벤트도 같다. 삭제는 커밋됐는데 알림이 남는 일이 없어야 한다.
 *
 * Outbox 저장이 실패하면 좋아요도 롤백된다. 같은 DB에 한 행 넣는 일이라 이게 실패할 상황이면
 * 좋아요 저장도 성하지 않다고 본다.
 */
@Component
@RequiredArgsConstructor
public class OutboxEventListener {
    private final OutboxRepository outboxRepository;
    private final EventJson eventJson;

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(NotificationEvent event) {
        outboxRepository.save(new Outbox(NotificationTopic.NAME,
                event.eventId(), event.recipientId(), eventJson.write(event), event.occurredAt(), RequestId.current()));
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(BlockEvent event) {
        outboxRepository.save(new Outbox(BlockTopic.NAME,
                event.eventId(), event.blockerId(), eventJson.write(event), event.occurredAt(), RequestId.current()));
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(MemberEvent event) {
        outboxRepository.save(new Outbox(MemberTopic.NAME,
                event.eventId(), event.memberId(), eventJson.write(event), event.occurredAt(), RequestId.current()));
    }
}
