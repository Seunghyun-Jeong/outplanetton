package com.example.notification.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.messages.notification.NotificationType;
import com.example.messages.push.PushPublisher;
import com.example.notification.entity.Notification;
import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.notification.NotificationDeliveryMetrics.Stage;
import com.example.messages.notification.NotificationEvent;
import com.example.notification.repository.DeletedNotificationTargetRepository;
import com.example.notification.repository.NotificationLatestActionRepository;
import com.example.notification.repository.ProcessedNotificationEventRepository;
import com.example.notification.repository.NotificationRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 알림을 만들지 말지 판단하는 규칙 테스트.
 * 팔로우·좋아요는 껐다 켜는 동작이라 중복을 막고, 댓글은 매번 알린다.
 */
@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    @Mock
    private NotificationRepository notificationRepository;

    @Mock
    private PushPublisher pushPublisher;

    @Mock
    private NotificationDeliveryMetrics metrics;

    @Mock
    private ProcessedNotificationEventRepository processedEventRepository;

    @Mock
    private NotificationLatestActionRepository latestActionRepository;

    @Mock
    private DeletedNotificationTargetRepository deletedTargetRepository;

    @InjectMocks
    private NotificationService notificationService;

    private final LocalDateTime occurredAt = LocalDateTime.now().minusNanos(5_000_000);

    @Test
    @DisplayName("남이 내 글에 좋아요를 누르면 알림을 만든다")
    void 좋아요_알림을_만든다() {
        notificationService.apply(created(2L, NotificationType.POST_LIKE, 10L));

        verify(notificationRepository).save(any(Notification.class));
    }

    @Test
    @DisplayName("내 행동으로 나에게는 알림이 오지 않는다")
    void 본인_행동은_알림이_없다() {
        notificationService.apply(created(1L, NotificationType.POST_LIKE, 10L));

        verify(notificationRepository, never()).save(any(Notification.class));
    }

    @Test
    @DisplayName("같은 좋아요 알림이 이미 있으면 다시 만들지 않는다")
    void 좋아요_알림은_중복되지_않는다() {
        stored(NotificationType.POST_LIKE, 10L);

        notificationService.apply(created(2L, NotificationType.POST_LIKE, 10L));

        verify(notificationRepository, never()).save(any(Notification.class));
    }

    @Test
    @DisplayName("댓글은 이미 알림이 있어도 매번 새로 만든다")
    void 댓글_알림은_매번_만든다() {
        notificationService.apply(created(2L, NotificationType.COMMENT, 10L));
        notificationService.apply(created(2L, NotificationType.COMMENT, 10L));

        verify(notificationRepository, times(2)).save(any(Notification.class));
    }

    @Test
    @DisplayName("멘션도 같은 사람이 여러 번 언급하면 매번 새로 만든다")
    void 멘션_알림은_매번_만든다() {
        notificationService.apply(created(2L, NotificationType.MENTION, 10L));
        notificationService.apply(created(2L, NotificationType.MENTION, 10L));

        verify(notificationRepository, times(2)).save(any(Notification.class));
    }

    @Test
    @DisplayName("알림이 만들어지면 받는 사람의 배지를 갱신한다")
    void 알림이_생기면_배지를_밀어준다() {
        notificationService.apply(created(2L, NotificationType.POST_LIKE, 10L));

        verify(pushPublisher).notificationBadge(1L, occurredAt);
    }

    @Test
    @DisplayName("팔로우를 취소하면 알림도 지운다")
    void 팔로우_취소하면_알림도_지운다() {
        Notification existing = stored(NotificationType.FOLLOW, null);

        notificationService.apply(cancelled(NotificationType.FOLLOW, null));

        verify(notificationRepository).delete(existing);
    }

    @Test
    @DisplayName("알림을 저장하면 발생부터 저장까지를 기록하고, 푸시 신호에 알림이 생긴 시각을 실어 보낸다")
    void 저장을_기록하고_푸시_신호를_보낸다() {
        notificationService.apply(created(2L, NotificationType.POST_LIKE, 10L));

        var order = inOrder(notificationRepository, metrics, pushPublisher);
        order.verify(notificationRepository).save(any(Notification.class));
        order.verify(metrics).record(Stage.SAVED, occurredAt);
        order.verify(pushPublisher).notificationBadge(1L, occurredAt);
        verify(metrics, never()).record(Stage.PUSHED, occurredAt);   // 푸시 지연은 세션이 있는 서버가 기록한다
    }

    @Test
    @DisplayName("중복이라 저장하지 않았거나 내 행동이면 아무것도 기록하지 않는다")
    void 저장하지_않으면_기록하지_않는다() {
        stored(NotificationType.POST_LIKE, 10L);

        notificationService.apply(created(2L, NotificationType.POST_LIKE, 10L));
        notificationService.apply(created(1L, NotificationType.POST_LIKE, 10L));

        verifyNoInteractions(metrics);
    }

    @Test
    @DisplayName("취소는 알림을 지워도 지연을 기록하지 않는다")
    void 취소는_기록하지_않는다() {
        stored(NotificationType.FOLLOW, null);

        notificationService.apply(cancelled(NotificationType.FOLLOW, null));

        verifyNoInteractions(metrics);
        verify(pushPublisher).notificationBadge(1L, null);   // 줄어든 배지는 알려야 한다
    }

    /** 받는 사람은 1번이다. 이미 저장돼 있다고 조회가 돌려줄 알림 */
    private Notification stored(NotificationType type, Long postId) {
        Notification notification = new Notification();
        notification.setRecipientId(1L);
        notification.setActorId(2L);
        notification.setType(type);
        notification.setPostId(postId);
        when(notificationRepository.findCandidates(any(), any(), any(), any())).thenReturn(List.of(notification));
        return notification;
    }

    private NotificationEvent created(Long actorId, NotificationType type, Long postId) {
        return event(NotificationEvent.Action.CREATE, actorId, type, postId);
    }

    private NotificationEvent cancelled(NotificationType type, Long postId) {
        return event(NotificationEvent.Action.CANCEL, 2L, type, postId);
    }

    private NotificationEvent event(NotificationEvent.Action action, Long actorId, NotificationType type, Long postId) {
        return new NotificationEvent(UUID.randomUUID().toString(), action, type, 1L, actorId, postId, null,
                occurredAt, null);
    }
}
