package com.example.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.Action;
import com.example.messages.notification.NotificationType;
import com.example.messages.push.PushPublisher;
import com.example.notification.entity.Notification;
import com.example.notification.repository.NotificationLatestActionRepository;
import com.example.notification.repository.NotificationRepository;
import com.example.notification.repository.ProcessedNotificationEventRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** 차단 때 두 사람 사이의 지난 알림을 지우는 규칙 */
@SpringBootTest
class NotificationBlockTest {

    private static final LocalDateTime T1 = LocalDateTime.of(2026, 12, 20, 10, 0, 0);
    private static final LocalDateTime T2 = T1.plusSeconds(1);
    private static final LocalDateTime T3 = T1.plusSeconds(2);

    private static final Long ME = 1L;
    private static final Long TARGET = 2L;
    private static final Long OTHER = 3L;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private ProcessedNotificationEventRepository processedEventRepository;

    @Autowired
    private NotificationLatestActionRepository latestActionRepository;

    @MockitoBean
    private PushPublisher pushPublisher;

    @AfterEach
    void tearDown() {
        notificationRepository.deleteAll();
        processedEventRepository.deleteAll();
        latestActionRepository.deleteAll();
    }

    @Test
    @DisplayName("두 사람 사이의 알림만 양쪽 모두 지워지고 안 읽은 수가 맞는다")
    void 둘_사이의_알림만_지운다() {
        notificationService.applyAll(List.of(
                like(ME, TARGET, T1), comment(TARGET, ME, T1), like(ME, OTHER, T1), like(TARGET, OTHER, T1)));
        clearInvocations(pushPublisher);

        notificationService.applyAll(List.of(blocked(ME, TARGET, T2), blocked(TARGET, ME, T2)));

        assertThat(notificationRepository.findAll())
                .extracting(Notification::getRecipientId, Notification::getActorId)
                .containsExactlyInAnyOrder(Tuple.tuple(ME, OTHER), Tuple.tuple(TARGET, OTHER));
        assertThat(notificationService.unreadCount(ME)).isEqualTo(1);
        assertThat(notificationService.unreadCount(TARGET)).isEqualTo(1);
        verify(pushPublisher).notificationBadge(ME, null);
        verify(pushPublisher).notificationBadge(TARGET, null);
    }

    @Test
    @DisplayName("읽은 알림만 지워지면 배지 푸시를 보내지 않는다")
    void 읽은_알림만_지우면_푸시_없음() {
        notificationService.apply(like(ME, TARGET, T1));
        notificationService.markAllAsRead(ME);
        clearInvocations(pushPublisher);

        notificationService.apply(blocked(ME, TARGET, T2));

        assertThat(notificationRepository.findAll()).isEmpty();
        verifyNoInteractions(pushPublisher);
    }

    @Test
    @DisplayName("같은 이벤트가 두 번 와도 결과가 같다")
    void 중복() {
        notificationService.apply(like(ME, TARGET, T1));
        NotificationEvent blocked = blocked(ME, TARGET, T2);

        notificationService.apply(blocked);
        clearInvocations(pushPublisher);
        notificationService.apply(blocked);

        assertThat(notificationRepository.findAll()).isEmpty();
        verify(pushPublisher, org.mockito.Mockito.never()).notificationBadge(any(), any());
    }

    @Test
    @DisplayName("같은 배치에서 좋아요 다음에 차단이 오면 알림이 남지 않는다")
    void 같은_배치() {
        notificationService.applyAll(List.of(like(ME, TARGET, T1), blocked(ME, TARGET, T2)));

        assertThat(notificationRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("옛 차단 이벤트가 늦게 와도 해제 뒤에 생긴 새 알림은 남는다")
    void 늦게_온_차단() {
        notificationService.applyAll(List.of(like(ME, TARGET, T1), comment(ME, TARGET, T3)));

        notificationService.apply(blocked(ME, TARGET, T2));

        assertThat(notificationRepository.findAll())
                .extracting(Notification::getType)
                .containsExactly(NotificationType.COMMENT);
    }

    private static NotificationEvent blocked(Long recipientId, Long actorId, LocalDateTime at) {
        return event(Action.ACTOR_BLOCKED, null, recipientId, actorId, null, at);
    }

    private static NotificationEvent like(Long recipientId, Long actorId, LocalDateTime at) {
        return event(Action.CREATE, NotificationType.POST_LIKE, recipientId, actorId, 10L, at);
    }

    private static NotificationEvent comment(Long recipientId, Long actorId, LocalDateTime at) {
        return event(Action.CREATE, NotificationType.COMMENT, recipientId, actorId, 10L, at);
    }

    private static NotificationEvent event(Action action, NotificationType type, Long recipientId, Long actorId,
                                           Long postId, LocalDateTime at) {
        return new NotificationEvent(UUID.randomUUID().toString(), action, type, recipientId, actorId, postId, null,
                at, null);
    }
}
