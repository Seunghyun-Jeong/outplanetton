package com.example.sns.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.sns.entity.Notification;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.event.NotificationDeliveryMetrics;
import com.example.sns.event.NotificationDeliveryMetrics.Stage;
import com.example.sns.repository.NotificationRepository;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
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
    private BadgeService badgeService;

    @Mock
    private NotificationDeliveryMetrics metrics;

    @InjectMocks
    private NotificationService notificationService;

    private final LocalDateTime occurredAt = LocalDateTime.now().minusNanos(5_000_000);

    private User author;
    private User actor;
    private Post post;

    @BeforeEach
    void setUp() {
        author = new User();
        author.setId(1L);

        actor = new User();
        actor.setId(2L);

        post = new Post();
        post.setId(10L);
        post.setAuthor(author);
    }

    @Test
    @DisplayName("남이 내 글에 좋아요를 누르면 알림을 만든다")
    void 좋아요_알림을_만든다() {
        when(notificationRepository.findByRecipientAndActorAndTypeAndPost(author, actor, Notification.Type.POST_LIKE, post))
                .thenReturn(List.of());

        notificationService.notify(author, actor, Notification.Type.POST_LIKE, post, null, occurredAt);

        verify(notificationRepository).save(any(Notification.class));
    }

    @Test
    @DisplayName("내 행동으로 나에게는 알림이 오지 않는다")
    void 본인_행동은_알림이_없다() {
        notificationService.notify(author, author, Notification.Type.POST_LIKE, post, null, occurredAt);

        verify(notificationRepository, never()).save(any(Notification.class));
    }

    @Test
    @DisplayName("같은 좋아요 알림이 이미 있으면 다시 만들지 않는다")
    void 좋아요_알림은_중복되지_않는다() {
        when(notificationRepository.findByRecipientAndActorAndTypeAndPost(author, actor, Notification.Type.POST_LIKE, post))
                .thenReturn(List.of(new Notification()));

        notificationService.notify(author, actor, Notification.Type.POST_LIKE, post, null, occurredAt);

        verify(notificationRepository, never()).save(any(Notification.class));
    }

    @Test
    @DisplayName("댓글은 이미 알림이 있어도 매번 새로 만든다")
    void 댓글_알림은_매번_만든다() {
        notificationService.notify(author, actor, Notification.Type.COMMENT, post, null, occurredAt);
        notificationService.notify(author, actor, Notification.Type.COMMENT, post, null, occurredAt);

        verify(notificationRepository, times(2)).save(any(Notification.class));
    }

    @Test
    @DisplayName("알림이 만들어지면 받는 사람의 배지를 갱신한다")
    void 알림이_생기면_배지를_밀어준다() {
        when(notificationRepository.findByRecipientAndActorAndTypeAndPost(author, actor, Notification.Type.POST_LIKE, post))
                .thenReturn(List.of());

        notificationService.notify(author, actor, Notification.Type.POST_LIKE, post, null, occurredAt);

        verify(badgeService).pushNotificationBadge(1L);
    }

    @Test
    @DisplayName("팔로우를 취소하면 알림도 지운다")
    void 팔로우_취소하면_알림도_지운다() {
        Notification existing = new Notification();
        when(notificationRepository.findByRecipientAndActorAndTypeAndPostIsNull(author, actor, Notification.Type.FOLLOW))
                .thenReturn(List.of(existing));

        notificationService.cancel(author, actor, Notification.Type.FOLLOW, null);

        verify(notificationRepository).delete(existing);
    }

    @Test
    @DisplayName("알림을 저장하면 발생부터 저장까지를 기록하고, 받는 사람에게 푸시를 보냈으면 푸시까지 기록한다")
    void 저장과_푸시를_차례로_기록한다() {
        when(notificationRepository.findByRecipientAndActorAndTypeAndPost(author, actor, Notification.Type.POST_LIKE, post))
                .thenReturn(List.of());
        when(badgeService.pushNotificationBadge(1L)).thenReturn(true);

        notificationService.notify(author, actor, Notification.Type.POST_LIKE, post, null, occurredAt);

        var order = inOrder(notificationRepository, metrics, badgeService);
        order.verify(notificationRepository).save(any(Notification.class));
        order.verify(metrics).record(Stage.SAVED, occurredAt);
        order.verify(badgeService).pushNotificationBadge(1L);
        order.verify(metrics).record(Stage.PUSHED, occurredAt);
    }

    @Test
    @DisplayName("받는 사람이 접속해 있지 않아 푸시를 보내지 않았으면 푸시는 기록하지 않는다")
    void 푸시를_보내지_않았으면_푸시는_기록하지_않는다() {
        when(notificationRepository.findByRecipientAndActorAndTypeAndPost(author, actor, Notification.Type.POST_LIKE, post))
                .thenReturn(List.of());
        when(badgeService.pushNotificationBadge(1L)).thenReturn(false);

        notificationService.notify(author, actor, Notification.Type.POST_LIKE, post, null, occurredAt);

        verify(metrics).record(Stage.SAVED, occurredAt);
        verify(metrics, never()).record(Stage.PUSHED, occurredAt);
    }

    @Test
    @DisplayName("중복이라 저장하지 않았거나 내 행동이면 아무것도 기록하지 않는다")
    void 저장하지_않으면_기록하지_않는다() {
        when(notificationRepository.findByRecipientAndActorAndTypeAndPost(author, actor, Notification.Type.POST_LIKE, post))
                .thenReturn(List.of(new Notification()));

        notificationService.notify(author, actor, Notification.Type.POST_LIKE, post, null, occurredAt);
        notificationService.notify(author, author, Notification.Type.POST_LIKE, post, null, occurredAt);

        verifyNoInteractions(metrics);
    }

    @Test
    @DisplayName("취소는 알림을 지워도 지연을 기록하지 않는다")
    void 취소는_기록하지_않는다() {
        when(notificationRepository.findByRecipientAndActorAndTypeAndPostIsNull(author, actor, Notification.Type.FOLLOW))
                .thenReturn(List.of(new Notification()));

        notificationService.cancel(author, actor, Notification.Type.FOLLOW, null);

        verifyNoInteractions(metrics);
    }
}
