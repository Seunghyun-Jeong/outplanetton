package com.example.sns.service;

import com.example.sns.dto.NotificationDto;
import com.example.sns.entity.Comment;
import com.example.sns.entity.Notification;
import com.example.sns.entity.NotificationLatestAction;
import com.example.sns.entity.Post;
import com.example.sns.entity.ProcessedNotificationEvent;
import com.example.sns.entity.User;
import com.example.sns.event.NotificationDeliveryMetrics;
import com.example.sns.event.NotificationDeliveryMetrics.ConsumeResult;
import com.example.sns.event.NotificationDeliveryMetrics.Stage;
import com.example.sns.event.NotificationEvent;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.NotificationLatestActionRepository;
import com.example.sns.repository.NotificationRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.ProcessedNotificationEventRepository;
import com.example.sns.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {
    private final NotificationRepository notificationRepository;
    private final BadgeService badgeService;
    private final UserRepository userRepository;
    private final PostRepository postRepository;
    private final CommentRepository commentRepository;
    private final NotificationDeliveryMetrics deliveryMetrics;
    private final ProcessedNotificationEventRepository processedEventRepository;
    private final NotificationLatestActionRepository latestActionRepository;

    /** 드롭다운에 보여줄 최근 알림 개수 */
    private static final int RECENT_SIZE = 20;

    /**
     * 알림 이벤트를 반영한다. 알림을 만들고 지우는 입구는 이것 하나이고, Kafka 소비자가 부른다.
     *
     * 반영하지 않고 넘기는 경우가 셋 있다. 모두 예외가 아니라 정상 종료다(예외로 두면 재시도 뒤 DLT로 가기 때문).
     * - 이미 반영한 eventId: Kafka는 같은 메시지를 두 번 줄 수 있다.
     * - 대상이 이미 지워짐(글, 댓글, 사용자): 알림은 잃어도 돈이 틀어지지 않는 도메인이고, 지워진 대상의 알림은
     *   의미가 없어진 이벤트다. DLT는 사람이 봐야 할 것만 모으는 곳이라 넣지 않는다. FK 위반 예외를 잡아서 처리하지 않고
     *   미리 확인하는 이유는, 예외가 나면 트랜잭션이 rollback-only이 되고 PK 중복과도 DB별 오류 문구를 읽어야 구분되기 때문이다.
     *   확인과 저장 사이에 지워지면 FK 위반 → 재시도 → 다음 시도에서 이 확인에 걸려 건너뛴다.
     * - 오래된 좋아요와 팔로우 이벤트: NotificationLatestAction 참고.
     *
     * 취소는 대상을 확인하지 않는다. 지울 알림이 없으면 원래 아무것도 하지 않는다.
     *
     * id로 프록시만 만들고 엔티티를 읽지 않는다. 알림 저장과 중복 확인에는 id만 있으면 된다.
     */
    @Transactional
    public void apply(NotificationEvent event) {
        if (processedEventRepository.existsById(event.eventId())) {
            skip(ConsumeResult.DUPLICATE, event);
            return;
        }
        processedEventRepository.save(new ProcessedNotificationEvent(event.eventId()));

        if (event.action() == NotificationEvent.Action.CREATE && !targetsExist(event)) {
            skip(ConsumeResult.SKIPPED, event);
            return;
        }
        if (event.type().isCancellable() && !recordLatestAction(event)) {
            skip(ConsumeResult.STALE, event);
            return;
        }

        User recipient = event.recipientId() != null ? userRepository.getReferenceById(event.recipientId()) : null;
        User actor = event.actorId() != null ? userRepository.getReferenceById(event.actorId()) : null;
        Post post = event.postId() != null ? postRepository.getReferenceById(event.postId()) : null;
        Comment comment = event.commentId() != null ? commentRepository.getReferenceById(event.commentId()) : null;

        if (event.action() == NotificationEvent.Action.CANCEL) {
            cancel(recipient, actor, event.type(), post);
        } else {
            notify(recipient, actor, event.type(), post, comment, event.occurredAt());
        }
    }

    private void skip(ConsumeResult result, NotificationEvent event) {
        deliveryMetrics.consumed(result);
        log.info("알림 이벤트 {}를 반영하지 않고 넘긴다({}): {} {}", event.eventId(), result, event.type(), event.action());
    }

    private boolean targetsExist(NotificationEvent event) {
        return existsOrAbsent(userRepository, event.recipientId())
                && existsOrAbsent(userRepository, event.actorId())
                && existsOrAbsent(postRepository, event.postId())
                && existsOrAbsent(commentRepository, event.commentId());
    }

    private static boolean existsOrAbsent(JpaRepository<?, Long> repository, Long id) {
        return id == null || repository.existsById(id);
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
     * occurredAt은 이벤트가 생긴 시각이다. 저장한 직후와 푸시를 보낸 직후에 지연을 기록한다.
     * 만들지 않은 경우와 푸시를 못 보낸 경우(접속 안 함)는 기록하지 않는다.
     * 댓글 알림처럼 어떤 댓글인지까지 함께 남겨야 하는 경우에는 comment도 넘긴다.
     */
    void notify(User recipient, User actor, Notification.Type type, Post post, Comment comment, LocalDateTime occurredAt) {
        if (recipient == null || actor == null) {
            return;
        }
        if (recipient.getId().equals(actor.getId())) {
            return;   // 내 행동으로 나에게 알림이 오지 않게
        }

        if (type.isCancellable() && findExisting(recipient, actor, type, post).isPresent()) {
            return;
        }

        Notification notification = new Notification();
        notification.setRecipient(recipient);
        notification.setActor(actor);
        notification.setType(type);
        notification.setPost(post);
        notification.setComment(comment);
        notificationRepository.save(notification);
        deliveryMetrics.record(Stage.SAVED, occurredAt);

        // 받는 사람이 접속 중이면 종 아이콘 배지가 바로 갱신되도록 밀어준다
        if (badgeService.pushNotificationBadge(recipient.getId())) {
            deliveryMetrics.record(Stage.PUSHED, occurredAt);
        }
    }

    /** 행동을 취소했을 때 (좋아요 취소, 언팔로우) 알림도 지운다 */
    void cancel(User recipient, User actor, Notification.Type type, Post post) {
        if (recipient == null || actor == null || recipient.getId().equals(actor.getId())) {
            return;
        }
        findExisting(recipient, actor, type, post).ifPresent(n -> {
            notificationRepository.delete(n);
            badgeService.pushNotificationBadge(recipient.getId());   // 취소로 줄어든 배지도 바로 반영
        });
    }

    private Optional<Notification> findExisting(User recipient, User actor, Notification.Type type, Post post) {
        List<Notification> found = post == null
                ? notificationRepository.findByRecipientAndActorAndTypeAndPostIsNull(recipient, actor, type)
                : notificationRepository.findByRecipientAndActorAndTypeAndPost(recipient, actor, type, post);
        return found.stream().findFirst();
    }

    public List<NotificationDto> getRecent(Long userId) {
        return notificationRepository.findRecent(userId, PageRequest.of(0, RECENT_SIZE)).stream()
                .filter(n -> !n.getActor().isSuspended())   // 정지된 유저의 알림은 가린다
                .map(this::toDto)
                .collect(Collectors.toList());
    }

    @Transactional
    public void markAllAsRead(Long userId) {
        notificationRepository.markAllAsRead(userId);
    }

    private NotificationDto toDto(Notification n) {
        return new NotificationDto(
                n.getId(),
                n.getType().name(),
                n.getActor().getUsername(),
                n.getActor().getId(),
                n.getActor().getProfileImageUrl(),
                n.getPost() != null ? n.getPost().getId() : null,
                n.getPost() != null ? n.getPost().getImageUrl() : null,
                n.getComment() != null ? n.getComment().getContent() : null,
                toMessage(n.getType()),
                n.getCreatedAt().toString(),
                n.isRead()
        );
    }

    private String toMessage(Notification.Type type) {
        switch (type) {
            case FOLLOW:
                return "회원님을 팔로우하기 시작했습니다.";
            case POST_LIKE:
                return "회원님의 게시글을 좋아합니다.";
            case COMMENT:
                return "회원님의 게시글에 댓글을 남겼습니다.";
            case MENTION:
                return "댓글에서 회원님을 언급했습니다.";
            default:
                return "";
        }
    }
}
