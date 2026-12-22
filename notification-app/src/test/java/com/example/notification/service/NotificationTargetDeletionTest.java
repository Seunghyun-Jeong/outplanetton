package com.example.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.DeletedTarget.Kind;
import com.example.messages.notification.NotificationType;
import com.example.messages.push.PushPublisher;
import com.example.notification.repository.NotificationRepository;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * 삭제 이벤트를 받으면 그 대상의 알림만 지우고 배지 신호를 내는지 확인한다.
 * 글, 댓글, 회원을 지울 때 어떤 삭제 이벤트가 나가는지는 sns-app의 NotificationTargetDeletionTest가 본다.
 */
@SpringBootTest
@Transactional
class NotificationTargetDeletionTest {

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private NotificationRepository notificationRepository;

    @MockitoBean
    private PushPublisher pushPublisher;

    @Test
    @DisplayName("글 삭제 이벤트는 그 글의 알림만 지우고, 안 읽은 알림이 있던 받는 사람에게 배지 신호를 낸다")
    void 글_삭제() {
        create(1L, 3L, NotificationType.POST_LIKE, 10L, null);
        create(2L, 3L, NotificationType.POST_LIKE, 11L, null);
        clearInvocations(pushPublisher);

        delete(Kind.POST, 10L);

        assertThat(rows()).containsExactly("2:3:POST_LIKE");
        verify(pushPublisher).notificationBadge(eq(1L), isNull());
        verify(pushPublisher, never()).notificationBadge(eq(2L), isNull());
    }

    @Test
    @DisplayName("댓글 삭제 이벤트가 댓글과 답글마다 오면 그 알림이 모두 사라지고 다른 댓글의 알림은 남는다")
    void 댓글_삭제() {
        create(1L, 2L, NotificationType.COMMENT, 10L, 100L);
        create(2L, 3L, NotificationType.MENTION, 10L, 101L);
        create(1L, 3L, NotificationType.COMMENT, 10L, 101L);
        create(1L, 2L, NotificationType.COMMENT, 10L, 102L);
        clearInvocations(pushPublisher);

        delete(Kind.COMMENT, 100L);
        delete(Kind.COMMENT, 101L);

        assertThat(rows()).containsExactly("1:2:COMMENT");
        verify(pushPublisher).notificationBadge(eq(2L), isNull());
    }

    @Test
    @DisplayName("회원 삭제 이벤트는 받은 알림과 보낸 알림을 지우고, 탈퇴한 사람에게는 배지 신호를 내지 않는다")
    void 탈퇴() {
        Long leaver = 1L;
        create(leaver, 2L, NotificationType.FOLLOW, null, null);
        create(2L, leaver, NotificationType.FOLLOW, null, null);
        // 탈퇴자의 글과 댓글에서 다른 사람끼리 생긴 알림
        create(3L, 2L, NotificationType.MENTION, 10L, 100L);
        create(3L, 2L, NotificationType.MENTION, 11L, 101L);
        // 남아야 하는 알림
        create(3L, 2L, NotificationType.FOLLOW, null, null);
        create(4L, 3L, NotificationType.POST_LIKE, 11L, null);
        clearInvocations(pushPublisher);

        delete(Kind.USER, leaver);
        delete(Kind.POST, 10L);
        delete(Kind.COMMENT, 101L);

        assertThat(rows()).containsExactlyInAnyOrder("3:2:FOLLOW", "4:3:POST_LIKE");
        // 3번은 탈퇴자의 글과 답글 양쪽에 알림이 있어 삭제 이벤트마다 신호를 받는다
        verify(pushPublisher, atLeastOnce()).notificationBadge(eq(3L), isNull());
        verify(pushPublisher, never()).notificationBadge(eq(leaver), isNull());
    }

    private void create(Long recipientId, Long actorId, NotificationType type, Long postId, Long commentId) {
        notificationService.apply(NotificationEvent.created(recipientId, actorId, type, postId, commentId));
    }

    private void delete(Kind kind, Long id) {
        notificationService.apply(NotificationEvent.targetDeleted(kind, id));
    }

    private List<String> rows() {
        return notificationRepository.findAll().stream()
                .map(n -> n.getRecipientId() + ":" + n.getActorId() + ":" + n.getType())
                .toList();
    }
}
