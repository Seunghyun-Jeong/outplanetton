package com.example.messages.notification;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 좋아요, 댓글, 팔로우가 "알림을 만들거나 지워 달라"고, 글, 댓글, 회원 삭제가 "그 대상의 알림을 지워 달라"고 남기는 기록.
 *
 * 엔티티가 아니라 id만 담는다. 받는 쪽(알림 앱)은 본 앱의 엔티티를 모른다. 또 이 이벤트는 원래 트랜잭션이 커밋된 뒤에 처리되는데,
 * 그때는 원래 영속성 컨텍스트가 닫혀 있어서 엔티티의 LAZY 필드를 읽을 수 없다.
 * Outbox 테이블에 저장하고 Kafka로 보낼 때도 이 모양 그대로 직렬화한다.
 *
 * eventId는 Kafka가 같은 메시지를 두 번 이상 줄 수 있어서(at-least-once) 넣었다.
 * 소비자(알림 앱의 NotificationService.apply)가 이 값으로 이미 처리한 이벤트를 걸러 낸다.
 * occurredAt은 지연 측정과, 순서가 바뀌어 온 좋아요와 팔로우를 걸러 내는 데 쓴다.
 *
 * TARGET_DELETED는 deletedTarget만 담고 type, recipientId 등은 null이다. 받는 사람이 없어 Kafka 키도 null이고
 * 어느 파티션으로 가든 된다. 그래서 알림 생성과의 순서는 파티션이 아니라 지워진 대상 기록
 * (알림 앱의 DeletedNotificationTarget)이 맡는다. 삭제보다 늦게 온 생성 이벤트는 그 기록을 보고 건너뛴다.
 * 다른 종류의 이벤트는 deletedTarget이 null이다. 이 필드가 생기기 전에 Outbox와 Kafka에 들어간 JSON에도 없다.
 *
 * ACTOR_BLOCKED는 "recipientId가 actorId에게서 받은 지난 알림을 지워 달라"는 뜻이라 두 id만 담는다(type은 null).
 * 받는 사람 id가 Kafka 키라, 앞서 밀려 있는 그 사람의 좋아요 뒤에 처리된다.
 */
public record NotificationEvent(
        String eventId,
        Action action,
        NotificationType type,
        Long recipientId,
        Long actorId,
        Long postId,
        Long commentId,
        LocalDateTime occurredAt,
        DeletedTarget deletedTarget
) {
    public enum Action { CREATE, CANCEL, TARGET_DELETED, ACTOR_BLOCKED }

    public record DeletedTarget(Kind kind, Long id) {
        public enum Kind { USER, POST, COMMENT }
    }

    public static NotificationEvent targetDeleted(DeletedTarget.Kind kind, Long id) {
        return new NotificationEvent(UUID.randomUUID().toString(), Action.TARGET_DELETED,
                null, null, null, null, null, LocalDateTime.now(), new DeletedTarget(kind, id));
    }

    public static NotificationEvent actorBlocked(Long recipientId, Long actorId) {
        return of(Action.ACTOR_BLOCKED, recipientId, actorId, null, null, null);
    }

    public static NotificationEvent created(Long recipientId, Long actorId, NotificationType type, Long postId) {
        return created(recipientId, actorId, type, postId, null);
    }

    public static NotificationEvent created(Long recipientId, Long actorId, NotificationType type, Long postId,
                                            Long commentId) {
        return of(Action.CREATE, recipientId, actorId, type, postId, commentId);
    }

    public static NotificationEvent cancelled(Long recipientId, Long actorId, NotificationType type, Long postId) {
        return of(Action.CANCEL, recipientId, actorId, type, postId, null);
    }

    private static NotificationEvent of(Action action, Long recipientId, Long actorId, NotificationType type,
                                        Long postId, Long commentId) {
        return new NotificationEvent(UUID.randomUUID().toString(), action, type, recipientId, actorId, postId,
                commentId, LocalDateTime.now(), null);
    }
}
