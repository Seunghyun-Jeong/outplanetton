package com.example.notification.service;

import com.example.messages.notification.NotificationType;
import com.example.messages.push.PushPublisher;
import com.example.messages.transaction.AfterCommit;
import com.example.notification.entity.DeletedNotificationTarget;
import com.example.notification.entity.Notification;
import com.example.notification.entity.NotificationLatestAction;
import com.example.notification.entity.ProcessedNotificationEvent;
import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.notification.NotificationDeliveryMetrics.ConsumeResult;
import com.example.messages.notification.NotificationDeliveryMetrics.Stage;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.DeletedTarget;
import com.example.notification.repository.DeletedNotificationTargetRepository;
import com.example.notification.repository.NotificationLatestActionRepository;
import com.example.notification.repository.NotificationRepository;
import com.example.notification.repository.ProcessedNotificationEventRepository;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {
    private final NotificationRepository notificationRepository;
    private final PushPublisher pushPublisher;
    private final NotificationDeliveryMetrics deliveryMetrics;
    private final ProcessedNotificationEventRepository processedEventRepository;
    private final NotificationLatestActionRepository latestActionRepository;
    private final DeletedNotificationTargetRepository deletedTargetRepository;

    /** 드롭다운에 보여줄 최근 알림 개수 */
    private static final int RECENT_SIZE = 20;

    /**
     * 여러 이벤트를 받은 순서대로 한 트랜잭션에서 반영한다. 커밋을 건마다 하지 않으려는 것이고, 규칙은 apply 그대로다.
     * 한 건이라도 실패하면 모두 롤백되므로 어느 건이 문제인지는 호출한 쪽이 apply로 한 건씩 다시 해서 찾는다.
     *
     * READ_COMMITTED인 이유: MySQL 기본값 REPEATABLE_READ면 배치의 첫 조회 때 만든 스냅숏을 끝까지 보므로,
     * 처리하는 동안 다른 서버가 커밋한 "지워진 대상" 기록이 보이지 않아 지워진 글의 알림이 남을 틈이 길어진다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void applyAll(List<NotificationEvent> events) {
        events.forEach(this::apply);
    }

    /**
     * 알림 이벤트를 반영한다. 알림을 만들고 지우는 입구는 이것과 여러 건을 묶는 applyAll이고, Kafka 소비자가 부른다.
     *
     * 반영하지 않고 넘기는 경우가 셋 있다. 모두 예외가 아니라 정상 종료다(예외로 두면 재시도 뒤 DLT로 가기 때문).
     * - 이미 반영한 eventId: Kafka는 같은 메시지를 두 번 줄 수 있다.
     * - 대상이 이미 지워짐(글, 댓글, 사용자): 알림은 잃어도 돈이 틀어지지 않는 도메인이고, 지워진 대상의 알림은
     *   의미가 없어진 이벤트다. DLT는 사람이 봐야 할 것만 모으는 곳이라 넣지 않는다. 회원, 글, 댓글 테이블은
     *   읽지 않고 삭제 이벤트가 남긴 기록(DeletedNotificationTarget)만 본다.
     * - 오래된 좋아요와 팔로우 이벤트: NotificationLatestAction 참고.
     *
     * 취소는 대상을 확인하지 않는다. 지울 알림이 없으면 원래 아무것도 하지 않는다.
     */
    @Transactional
    public void apply(NotificationEvent event) {
        if (processedEventRepository.existsById(event.eventId())) {
            skip(ConsumeResult.DUPLICATE, event);
            return;
        }
        processedEventRepository.save(new ProcessedNotificationEvent(event.eventId()));

        if (event.action() == NotificationEvent.Action.TARGET_DELETED) {
            removeTargetNotifications(event.deletedTarget());
            return;
        }
        if (event.action() == NotificationEvent.Action.CREATE && hasDeletedTarget(event)) {
            skip(ConsumeResult.SKIPPED, event);
            return;
        }
        if (event.type().isCancellable() && !recordLatestAction(event)) {
            skip(ConsumeResult.STALE, event);
            return;
        }

        if (event.action() == NotificationEvent.Action.CANCEL) {
            cancel(event.recipientId(), event.actorId(), event.type(), event.postId());
        } else {
            notify(event.recipientId(), event.actorId(), event.type(), event.postId(), event.commentId(),
                    event.occurredAt());
        }
    }

    /**
     * 지워진 대상의 알림을 지우고 지워진 대상으로 기록한다.
     * 서로 다른 이벤트가 같은 대상을 지울 수 있어서, 기록이 이미 있으면 다시 넣지 않는다(PK 위반은 재시도와 DLT로 간다).
     */
    private void removeTargetNotifications(DeletedTarget target) {
        if (!deletedTargetRepository.existsById(DeletedNotificationTarget.keyOf(target.kind(), target.id()))) {
            deletedTargetRepository.save(new DeletedNotificationTarget(target));
        }

        Long id = target.id();
        List<Long> unreadRecipients = switch (target.kind()) {
            case USER -> notificationRepository.findUnreadRecipientIdsByActorId(id);
            case POST -> notificationRepository.findUnreadRecipientIdsByPostId(id);
            case COMMENT -> notificationRepository.findUnreadRecipientIdsByCommentId(id);
        };
        switch (target.kind()) {
            case USER -> notificationRepository.deleteByUser(id);
            case POST -> notificationRepository.deleteByPost(id);
            case COMMENT -> notificationRepository.deleteByComment(id);
        }
        unreadRecipients.forEach(recipientId -> pushPublisher.notificationBadge(recipientId, null));
    }

    private void skip(ConsumeResult result, NotificationEvent event) {
        // 배치가 롤백되면 한 건씩 다시 반영하므로 커밋 전에 세면 두 번 센다
        AfterCommit.run(() -> deliveryMetrics.consumed(result));
        log.info("알림 이벤트 {}를 반영하지 않고 넘긴다({}): {} {}", event.eventId(), result, event.type(), event.action());
    }

    private boolean hasDeletedTarget(NotificationEvent event) {
        List<String> keys = new ArrayList<>();
        addKey(keys, DeletedTarget.Kind.USER, event.recipientId());
        addKey(keys, DeletedTarget.Kind.USER, event.actorId());
        addKey(keys, DeletedTarget.Kind.POST, event.postId());
        addKey(keys, DeletedTarget.Kind.COMMENT, event.commentId());
        return deletedTargetRepository.existsByIdIn(keys);
    }

    private static void addKey(List<String> keys, DeletedTarget.Kind kind, Long id) {
        if (id != null) {
            keys.add(DeletedNotificationTarget.keyOf(kind, id));
        }
    }

    /** 이 이벤트가 같은 키의 마지막 행동보다 새것이면 기록하고 true, 오래된 것이면 false */
    private boolean recordLatestAction(NotificationEvent event) {
        Optional<NotificationLatestAction> latest = latestActionRepository.findById(NotificationLatestAction.keyOf(event));
        if (latest.isEmpty()) {
            latestActionRepository.save(new NotificationLatestAction(event));
            return true;
        }
        if (latest.get().isNewerThan(event)) {
            return false;
        }
        latest.get().update(event);
        return true;
    }

    /**
     * 알림을 만든다.
     * 본인이 자기 글에 한 행동은 알림을 만들지 않고,
     * 같은 알림이 이미 있으면 다시 만들지 않는다.
     *
     * occurredAt은 이벤트가 생긴 시각이다. 저장이 커밋된 뒤에 지연을 기록하고, 푸시 신호에 실어 보낸다.
     * 푸시를 실제로 보낸 지연은 받는 사람의 세션이 있는 본 앱 서버가 기록한다(PushSubscriber). 만들지 않은 경우는 기록하지 않는다.
     * 댓글 알림처럼 어떤 댓글인지까지 함께 남겨야 하는 경우에는 comment도 넘긴다.
     */
    void notify(Long recipientId, Long actorId, NotificationType type, Long postId, Long commentId,
                LocalDateTime occurredAt) {
        if (recipientId == null || actorId == null) {
            return;
        }
        if (recipientId.equals(actorId)) {
            return;   // 내 행동으로 나에게 알림이 오지 않게
        }

        if (type.isCancellable() && findExisting(recipientId, actorId, type, postId).isPresent()) {
            return;
        }

        Notification notification = new Notification();
        notification.setRecipientId(recipientId);
        notification.setActorId(actorId);
        notification.setType(type);
        notification.setPostId(postId);
        notification.setCommentId(commentId);
        notificationRepository.save(notification);
        AfterCommit.run(() -> deliveryMetrics.record(Stage.SAVED, occurredAt));

        // 받는 사람이 접속 중이면 종 아이콘 배지가 바로 갱신되도록 밀어준다
        pushPublisher.notificationBadge(recipientId, occurredAt);
    }

    /** 행동을 취소했을 때 (좋아요 취소, 언팔로우) 알림도 지운다 */
    void cancel(Long recipientId, Long actorId, NotificationType type, Long postId) {
        if (recipientId == null || actorId == null || recipientId.equals(actorId)) {
            return;
        }
        findExisting(recipientId, actorId, type, postId).ifPresent(n -> {
            notificationRepository.delete(n);
            pushPublisher.notificationBadge(recipientId, null);   // 취소로 줄어든 배지도 바로 반영
        });
    }

    private Optional<Notification> findExisting(Long recipientId, Long actorId, NotificationType type, Long postId) {
        List<Notification> found = postId == null
                ? notificationRepository.findByRecipientIdAndActorIdAndTypeAndPostIdIsNull(recipientId, actorId, type)
                : notificationRepository.findByRecipientIdAndActorIdAndTypeAndPostId(recipientId, actorId, type, postId);
        return found.stream().findFirst();
    }

    /** 최근 알림. 화면에 필요한 회원, 글, 댓글의 값은 본 앱의 NotificationListService가 붙인다 */
    public List<Notification> getRecent(Long userId) {
        return notificationRepository.findRecent(userId, PageRequest.of(0, RECENT_SIZE));
    }

    public long unreadCount(Long userId) {
        return notificationRepository.countByRecipientIdAndIsReadFalse(userId);
    }

    @Transactional
    public void markAllAsRead(Long userId) {
        notificationRepository.markAllAsRead(userId);
    }
}
