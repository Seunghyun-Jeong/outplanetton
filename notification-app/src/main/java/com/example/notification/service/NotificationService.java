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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    /** 알림 이벤트 한 건을 반영한다. 규칙과 반환값은 applyAll에 있다 */
    @Transactional
    public Optional<ConsumeResult> apply(NotificationEvent event) {
        return applyAll(List.of(event)).get(0);
    }

    /**
     * 알림 이벤트를 받은 순서대로 한 트랜잭션에서 반영한다. 알림을 만들고 지우는 곳은 여기 하나이고, Kafka 소비자가 부른다.
     * 한 건이라도 실패하면 모두 롤백되므로 어느 건이 문제인지는 호출한 쪽이 apply로 한 건씩 다시 해서 찾는다.
     *
     * 반영하지 않고 넘기는 경우가 셋 있다. 모두 예외가 아니라 정상 종료다(예외로 두면 재시도 뒤 DLT로 가기 때문).
     * - 이미 반영한 eventId: Kafka는 같은 메시지를 두 번 줄 수 있다.
     * - 대상이 이미 지워짐(글, 댓글, 사용자): 알림은 잃어도 돈이 틀어지지 않는 도메인이고, 지워진 대상의 알림은
     *   의미가 없어진 이벤트다. DLT는 사람이 봐야 할 것만 모으는 곳이라 넣지 않는다. 회원, 글, 댓글 테이블은
     *   읽지 않고 삭제 이벤트가 남긴 기록(DeletedNotificationTarget)만 본다.
     * - 오래된 좋아요와 팔로우 이벤트: NotificationLatestAction 참고.
     *
     * 취소는 대상을 확인하지 않는다. 지울 알림이 없으면 원래 아무것도 하지 않는다.
     *
     * 삭제와 차단 이벤트에서 배치를 나눈다. 벌크 DELETE가 영속성 컨텍스트를 비워서, 미리 조회한 엔티티가 detach되고
     * 그 뒤의 변경은 저장되지 않기 때문이다. 그래서 삭제 뒤의 이벤트는 다시 조회해서 반영한다.
     *
     * 이벤트 순서대로 결과를 돌려준다. 비어 있으면 반영한 것이고, 값이 있으면 넘긴 이유다. 롤백될 수 있어 여기서
     * 로그를 찍지 않고, 커밋 뒤에 부른 쪽이 찍는다.
     */
    @Transactional
    public List<Optional<ConsumeResult>> applyAll(List<NotificationEvent> events) {
        List<Optional<ConsumeResult>> results = new ArrayList<>(events.size());
        int from = 0;
        for (int i = 0; i < events.size(); i++) {
            if (deletesInBulk(events.get(i))) {
                applyUntilDeletion(events.subList(from, i), results);
                results.add(applyBulkDeletion(events.get(i)));
                from = i + 1;
            }
        }
        applyUntilDeletion(events.subList(from, events.size()), results);
        return results;
    }

    private static boolean deletesInBulk(NotificationEvent event) {
        return event.action() == NotificationEvent.Action.TARGET_DELETED
                || event.action() == NotificationEvent.Action.ACTOR_BLOCKED;
    }

    /**
     * 삭제와 차단 이벤트가 없는 구간을 반영한다. 필요한 것을 한 번씩만 조회해 두고, 앞 이벤트가 바꾼 것을 뒤 이벤트가 보도록
     * 메모리에서 이어서 판단한다. 쓰기는 판단이 끝난 뒤에 모아서 한다.
     */
    private void applyUntilDeletion(List<NotificationEvent> events, List<Optional<ConsumeResult>> results) {
        if (events.isEmpty()) {
            return;
        }
        Loaded loaded = load(events);
        List<ProcessedNotificationEvent> processed = new ArrayList<>();
        List<NotificationLatestAction> newActions = new ArrayList<>();
        List<Runnable> notificationWrites = new ArrayList<>();

        for (NotificationEvent event : events) {
            if (!loaded.processedIds().add(event.eventId())) {
                results.add(skip(ConsumeResult.DUPLICATE));
                continue;
            }
            processed.add(new ProcessedNotificationEvent(event.eventId()));

            if (event.action() == NotificationEvent.Action.CREATE
                    && deletedKeysOf(event).anyMatch(loaded.deletedKeys()::contains)) {
                results.add(skip(ConsumeResult.SKIPPED));
                continue;
            }
            if (event.type().isCancellable() && !recordLatestAction(event, loaded.latestActions(), newActions)) {
                results.add(skip(ConsumeResult.STALE));
                continue;
            }
            results.add(Optional.empty());
            if (!concernsOther(event)) {
                continue;
            }

            if (event.action() == NotificationEvent.Action.CANCEL) {
                cancel(event, loaded.notifications(), notificationWrites);
            } else {
                notify(event, loaded.notifications(), notificationWrites);
            }
        }

        // Notification은 IDENTITY라 save하면 바로 INSERT가 나가고, Hibernate는 그 앞에 쌓인 INSERT부터 내보낸다.
        // 처리 기록을 사이사이에 저장하면 한 건씩 나가므로 알림을 모두 쓴 뒤에 저장해 JDBC 배치로 묶는다
        notificationWrites.forEach(Runnable::run);
        processedEventRepository.saveAll(processed);
        latestActionRepository.saveAll(newActions);
    }

    private Loaded load(List<NotificationEvent> events) {
        Set<String> eventIds = new HashSet<>();
        Set<String> targetKeys = new HashSet<>();
        Set<String> actionKeys = new HashSet<>();
        Set<Long> recipientIds = new HashSet<>();
        Set<Long> actorIds = new HashSet<>();
        Set<NotificationType> types = new HashSet<>();
        Set<Long> postIds = new HashSet<>();
        for (NotificationEvent event : events) {
            eventIds.add(event.eventId());
            if (event.action() == NotificationEvent.Action.CREATE) {
                deletedKeysOf(event).forEach(targetKeys::add);
            }
            if (!event.type().isCancellable()) {
                continue;
            }
            actionKeys.add(NotificationLatestAction.keyOf(event));
            if (concernsOther(event)) {
                recipientIds.add(event.recipientId());
                actorIds.add(event.actorId());
                types.add(event.type());
                if (event.postId() != null) {
                    postIds.add(event.postId());
                }
            }
        }

        // findAllById는 id가 비어 있으면 조회하지 않는다
        Set<String> processedIds = processedEventRepository.findAllById(eventIds).stream()
                .map(ProcessedNotificationEvent::getId)
                .collect(Collectors.toCollection(HashSet::new));
        Set<String> deletedKeys = deletedTargetRepository.findAllById(targetKeys).stream()
                .map(DeletedNotificationTarget::getId)
                .collect(Collectors.toSet());
        Map<String, NotificationLatestAction> latestActions = latestActionRepository.findAllById(actionKeys).stream()
                .collect(Collectors.toMap(NotificationLatestAction::getId, Function.identity()));
        Map<String, List<Notification>> notifications = new HashMap<>();
        if (!recipientIds.isEmpty()) {
            // 조건을 따로따로 걸어 조합이 다른 알림도 섞여 오지만, 정확한 키로 찾으므로 결과에 영향이 없다
            for (Notification n : notificationRepository.findCandidates(recipientIds, actorIds, types, postIds)) {
                notifications.computeIfAbsent(keyOf(n), key -> new ArrayList<>()).add(n);
            }
        }
        return new Loaded(processedIds, deletedKeys, latestActions, notifications);
    }

    private Optional<ConsumeResult> applyBulkDeletion(NotificationEvent event) {
        if (processedEventRepository.existsById(event.eventId())) {
            return skip(ConsumeResult.DUPLICATE);
        }
        processedEventRepository.save(new ProcessedNotificationEvent(event.eventId()));
        if (event.action() == NotificationEvent.Action.ACTOR_BLOCKED) {
            removeActorNotifications(event);
        } else {
            removeTargetNotifications(event.deletedTarget());
        }
        return Optional.empty();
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

    /**
     * 차단한 사이의 지난 알림을 지운다. 이벤트보다 뒤에 생긴 알림은 해제 뒤의 것이라 남긴다(Notification.createdAt).
     */
    private void removeActorNotifications(NotificationEvent event) {
        boolean unread = notificationRepository.existsByRecipientIdAndActorIdAndCreatedAtLessThanEqualAndIsReadFalse(
                event.recipientId(), event.actorId(), event.occurredAt());
        notificationRepository.deleteByActorUntil(event.recipientId(), event.actorId(), event.occurredAt());
        if (unread) {
            pushPublisher.notificationBadge(event.recipientId(), null);
        }
    }

    private Optional<ConsumeResult> skip(ConsumeResult result) {
        // 배치가 롤백되면 한 건씩 다시 반영하므로 커밋 전에 세면 두 번 센다
        AfterCommit.run(() -> deliveryMetrics.consumed(result));
        return Optional.of(result);
    }

    /** 이 중 하나라도 지워졌으면 알림을 만들지 않는다 */
    private static Stream<String> deletedKeysOf(NotificationEvent event) {
        return Stream.of(
                        deletedKey(DeletedTarget.Kind.USER, event.recipientId()),
                        deletedKey(DeletedTarget.Kind.USER, event.actorId()),
                        deletedKey(DeletedTarget.Kind.POST, event.postId()),
                        deletedKey(DeletedTarget.Kind.COMMENT, event.commentId()))
                .filter(Objects::nonNull);
    }

    private static String deletedKey(DeletedTarget.Kind kind, Long id) {
        return id == null ? null : DeletedNotificationTarget.keyOf(kind, id);
    }

    /** 이 이벤트가 같은 키의 마지막 행동보다 새것이면 기록하고 true, 오래된 것이면 false */
    private boolean recordLatestAction(NotificationEvent event, Map<String, NotificationLatestAction> latestActions,
                                       List<NotificationLatestAction> newActions) {
        String key = NotificationLatestAction.keyOf(event);
        NotificationLatestAction latest = latestActions.get(key);
        if (latest == null) {
            latest = new NotificationLatestAction(event);
            latestActions.put(key, latest);
            newActions.add(latest);
            return true;
        }
        if (latest.isNewerThan(event)) {
            return false;
        }
        latest.update(event);
        return true;
    }

    /** 내 행동으로 나에게 알림이 오지 않게 한다 */
    private static boolean concernsOther(NotificationEvent event) {
        return event.recipientId() != null && event.actorId() != null
                && !event.recipientId().equals(event.actorId());
    }

    private static String keyOf(Notification n) {
        return NotificationLatestAction.keyOf(n.getType(), n.getRecipientId(), n.getActorId(), n.getPostId());
    }

    /**
     * 알림을 만든다. 취소가 있는 종류는 같은 알림이 이미 있으면 다시 만들지 않는다.
     *
     * occurredAt은 이벤트가 생긴 시각이다. 저장이 커밋된 뒤에 지연을 기록하고, 푸시 신호에 실어 보낸다.
     * 푸시를 실제로 보낸 지연은 받는 사람의 세션이 있는 본 앱 서버가 기록한다(PushSubscriber). 만들지 않은 경우는 기록하지 않는다.
     */
    private void notify(NotificationEvent event, Map<String, List<Notification>> existing, List<Runnable> writes) {
        Notification notification = new Notification();
        notification.setRecipientId(event.recipientId());
        notification.setActorId(event.actorId());
        notification.setType(event.type());
        notification.setPostId(event.postId());
        notification.setCommentId(event.commentId());
        notification.setCreatedAt(event.occurredAt());

        if (event.type().isCancellable()) {
            List<Notification> same = existing.computeIfAbsent(keyOf(notification), key -> new ArrayList<>());
            if (!same.isEmpty()) {
                return;
            }
            same.add(notification);
        }
        writes.add(() -> {
            notificationRepository.save(notification);
            AfterCommit.run(() -> deliveryMetrics.record(Stage.SAVED, event.occurredAt()));
            // 받는 사람이 접속 중이면 종 아이콘 배지가 바로 갱신되도록 밀어준다
            pushPublisher.notificationBadge(event.recipientId(), event.occurredAt());
        });
    }

    /** 행동을 취소했을 때 (좋아요 취소, 언팔로우) 알림도 지운다 */
    private void cancel(NotificationEvent event, Map<String, List<Notification>> existing, List<Runnable> writes) {
        List<Notification> same = existing.get(NotificationLatestAction.keyOf(event));
        if (same == null || same.isEmpty()) {
            return;
        }
        Notification notification = same.remove(0);
        writes.add(() -> {
            notificationRepository.delete(notification);
            pushPublisher.notificationBadge(event.recipientId(), null);   // 취소로 줄어든 배지도 바로 반영
        });
    }

    /** 한 구간에서 미리 조회한 것. 이벤트를 반영하면서 갱신한다 */
    private record Loaded(Set<String> processedIds, Set<String> deletedKeys,
                          Map<String, NotificationLatestAction> latestActions,
                          Map<String, List<Notification>> notifications) {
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
