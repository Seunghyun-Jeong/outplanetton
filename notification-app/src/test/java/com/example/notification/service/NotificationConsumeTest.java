package com.example.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.Action;
import com.example.messages.notification.NotificationEvent.DeletedTarget.Kind;
import com.example.messages.notification.NotificationType;
import com.example.notification.entity.DeletedNotificationTarget;
import com.example.notification.entity.NotificationLatestAction;
import com.example.notification.event.NotificationRecordCleanupScheduler;
import com.example.notification.repository.DeletedNotificationTargetRepository;
import com.example.notification.repository.NotificationLatestActionRepository;
import com.example.notification.repository.NotificationRepository;
import com.example.notification.repository.ProcessedNotificationEventRepository;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/**
 * Kafka가 같은 이벤트를 두 번 주거나 순서가 바뀌어 줘도 알림이 한 번만, 맞는 상태로 남는지 확인한다.
 * 소비자가 부르는 NotificationService.apply를 직접 부른다. Kafka를 거치는 재시도와 DLT는 NotificationConsumerFailureTest가 본다.
 *
 * 결과 메트릭은 커밋 뒤에 세므로 트랜잭션으로 감싸지 않고, 끝나고 직접 지운다.
 */
@SpringBootTest
class NotificationConsumeTest {

    private static final LocalDateTime T1 = LocalDateTime.of(2026, 12, 20, 10, 0, 0);
    private static final LocalDateTime T2 = T1.plusSeconds(1);
    private static final LocalDateTime T3 = T1.plusSeconds(2);

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private ProcessedNotificationEventRepository processedEventRepository;

    @Autowired
    private NotificationLatestActionRepository latestActionRepository;

    @Autowired
    private DeletedNotificationTargetRepository deletedTargetRepository;

    @Autowired
    private MeterRegistry registry;

    @Autowired
    private EntityManager entityManager;

    private final Long author = 1L;
    private final Long actor = 2L;
    private final Long post = 10L;

    @AfterEach
    void tearDown() {
        notificationRepository.deleteAll();
        processedEventRepository.deleteAll();
        latestActionRepository.deleteAll();
        deletedTargetRepository.deleteAll();
    }

    @Test
    @DisplayName("같은 댓글 이벤트를 두 번 반영해도 알림은 한 줄이고 중복으로 센다")
    void 같은_이벤트는_한_번만_반영한다() {
        Long comment = 20L;
        NotificationEvent event = event(Action.CREATE, NotificationType.COMMENT, comment, T1);
        double before = count("duplicate");

        notificationService.apply(event);
        notificationService.apply(event);

        assertThat(notificationRepository.findAll()).hasSize(1);
        assertThat(count("duplicate") - before).isEqualTo(1);
    }

    @Test
    @DisplayName("좋아요, 취소 뒤에 좋아요 이벤트가 다시 와도 알림이 되살아나지 않는다")
    void 지난_좋아요_이벤트가_다시_와도_알림이_없다() {
        NotificationEvent like = event(Action.CREATE, NotificationType.POST_LIKE, null, T1);
        NotificationEvent cancel = event(Action.CANCEL, NotificationType.POST_LIKE, null, T2);

        notificationService.apply(like);
        assertThat(notificationRepository.findAll()).hasSize(1);
        notificationService.apply(cancel);
        notificationService.apply(like);

        assertThat(notificationRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("취소가 먼저 반영된 뒤 더 오래된 좋아요가 늦게 와도 알림이 없고, 그 뒤의 새 좋아요는 알림이 생긴다")
    void 늦게_온_좋아요는_버리고_새_좋아요는_반영한다() {
        double before = count("stale");

        notificationService.apply(event(Action.CANCEL, NotificationType.POST_LIKE, null, T2));
        notificationService.apply(event(Action.CREATE, NotificationType.POST_LIKE, null, T1));

        assertThat(notificationRepository.findAll()).isEmpty();
        assertThat(count("stale") - before).isEqualTo(1);

        notificationService.apply(event(Action.CREATE, NotificationType.POST_LIKE, null, T3));

        assertThat(notificationRepository.findAll()).hasSize(1);
    }

    @Test
    @DisplayName("릴레이가 다시 보내 취소, 좋아요, 취소 순서로 와도 알림이 남지 않는다")
    void 다시_보낸_순서로_와도_알림이_없다() {
        NotificationEvent like = event(Action.CREATE, NotificationType.POST_LIKE, null, T1);
        NotificationEvent cancel = event(Action.CANCEL, NotificationType.POST_LIKE, null, T2);

        notificationService.apply(cancel);
        notificationService.apply(like);
        notificationService.apply(cancel);

        assertThat(notificationRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("글이 없는 팔로우도 늦게 온 팔로우를 버린다")
    void 팔로우도_늦게_온_것은_버린다() {
        notificationService.apply(followEvent(Action.CANCEL, T2));
        notificationService.apply(followEvent(Action.CREATE, T1));

        assertThat(notificationRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("글 삭제가 먼저 반영된 뒤 늦게 온 좋아요와 댓글은 알림을 만들지 않고 건너뜀으로 센다")
    void 지워진_글의_이벤트는_건너뛴다() {
        Long comment = 20L;
        NotificationEvent like = event(Action.CREATE, NotificationType.POST_LIKE, null, T1);
        NotificationEvent commented = event(Action.CREATE, NotificationType.COMMENT, comment, T1);
        notificationService.apply(NotificationEvent.targetDeleted(Kind.POST, post));
        double before = count("skipped");

        notificationService.apply(like);
        notificationService.apply(commented);

        assertThat(notificationRepository.findAll()).isEmpty();
        assertThat(count("skipped") - before).isEqualTo(2);
    }

    @Test
    @DisplayName("댓글 삭제가 먼저 반영된 뒤 늦게 온 댓글 알림은 건너뛴다")
    void 지워진_댓글의_이벤트는_건너뛴다() {
        Long comment = 20L;
        notificationService.apply(NotificationEvent.targetDeleted(Kind.COMMENT, comment));

        notificationService.apply(event(Action.CREATE, NotificationType.COMMENT, comment, T1));

        assertThat(notificationRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("보낸 사람 삭제가 먼저 반영됐으면 건너뛰고, 받는 사람이 지워진 경우도 같다")
    void 지워진_사용자의_이벤트는_건너뛴다() {
        NotificationEvent event = event(Action.CREATE, NotificationType.POST_LIKE, null, T1);
        notificationService.apply(NotificationEvent.targetDeleted(Kind.USER, actor));
        double before = count("skipped");

        notificationService.apply(event);

        assertThat(notificationRepository.findAll()).isEmpty();
        assertThat(count("skipped") - before).isEqualTo(1);

        Long another = 3L;
        notificationService.apply(NotificationEvent.targetDeleted(Kind.USER, author));
        notificationService.apply(NotificationEvent.created(author, another, NotificationType.FOLLOW, null));

        assertThat(notificationRepository.findAll()).isEmpty();
        assertThat(count("skipped") - before).isEqualTo(2);
    }

    @Test
    @DisplayName("같은 삭제 이벤트를 두 번, 같은 대상의 다른 삭제 이벤트를 또 반영해도 예외가 없다")
    void 삭제_이벤트는_여러_번_와도_된다() {
        notificationService.apply(event(Action.CREATE, NotificationType.POST_LIKE, null, T1));
        NotificationEvent deleted = NotificationEvent.targetDeleted(Kind.POST, post);

        notificationService.apply(deleted);
        notificationService.apply(deleted);
        notificationService.apply(NotificationEvent.targetDeleted(Kind.POST, post));

        assertThat(notificationRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("정리는 기준 시각 전의 처리 기록과 마지막 행동 기록만 지운다")
    void 오래된_기록만_지운다() {
        NotificationEvent event = event(Action.CREATE, NotificationType.POST_LIKE, null, T1);
        notificationService.apply(event);
        notificationService.apply(NotificationEvent.targetDeleted(Kind.COMMENT, 999L));
        String deletedKey = DeletedNotificationTarget.keyOf(Kind.COMMENT, 999L);

        processedEventRepository.deleteProcessedBefore(LocalDateTime.now().minusHours(1));
        latestActionRepository.deleteUpdatedBefore(LocalDateTime.now().minusHours(1));
        deletedTargetRepository.deleteDeletedBefore(LocalDateTime.now().minusHours(1));
        assertThat(deletedTargetRepository.existsById(deletedKey)).isTrue();
        assertThat(processedEventRepository.existsById(event.eventId())).isTrue();
        assertThat(latestActionRepository.existsById(NotificationLatestAction.keyOf(event))).isTrue();

        assertThat(processedEventRepository.deleteProcessedBefore(LocalDateTime.now().plusHours(1))).isPositive();
        assertThat(latestActionRepository.deleteUpdatedBefore(LocalDateTime.now().plusHours(1))).isPositive();
        assertThat(deletedTargetRepository.deleteDeletedBefore(LocalDateTime.now().plusHours(1))).isPositive();
        assertThat(deletedTargetRepository.existsById(deletedKey)).isFalse();
        assertThat(processedEventRepository.existsById(event.eventId())).isFalse();
        assertThat(latestActionRepository.existsById(NotificationLatestAction.keyOf(event))).isFalse();
    }

    @Test
    @DisplayName("14일 정리 작업이 지워진 대상 기록도 지운다")
    void 정리_작업에_지워진_대상_기록이_포함된다() {
        DeletedNotificationTargetRepository targets = mock(DeletedNotificationTargetRepository.class);
        NotificationRecordCleanupScheduler scheduler = new NotificationRecordCleanupScheduler(
                mock(ProcessedNotificationEventRepository.class), mock(NotificationLatestActionRepository.class), targets);

        scheduler.cleanUpConsumptionRecords();

        verify(targets).deleteDeletedBefore(argThat(cutoff -> cutoff.isBefore(LocalDateTime.now().minusDays(13))
                && cutoff.isAfter(LocalDateTime.now().minusDays(15))));
    }

    @Test
    @Transactional
    @DisplayName("같은 키를 두 트랜잭션이 읽고 둘 다 갱신하면 늦게 커밋한 쪽이 낙관적 락 예외로 실패한다")
    void 동시_갱신은_늦은_쪽이_실패한다() {
        NotificationEvent first = event(Action.CREATE, NotificationType.POST_LIKE, null, T1);
        notificationService.apply(first);
        entityManager.flush();
        entityManager.clear();
        String key = NotificationLatestAction.keyOf(first);
        NotificationLatestAction mine = latestActionRepository.findById(key).orElseThrow();
        entityManager.detach(mine);
        // 다른 소비자가 먼저 같은 줄을 갱신해 커밋한 것과 같다
        latestActionRepository.findById(key).orElseThrow().update(event(Action.CANCEL, NotificationType.POST_LIKE, null, T2));
        entityManager.flush();
        entityManager.clear();

        mine.update(event(Action.CANCEL, NotificationType.POST_LIKE, null, T3));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> {
            latestActionRepository.saveAndFlush(mine);
        }).isInstanceOf(org.springframework.orm.ObjectOptimisticLockingFailureException.class);
    }

    private NotificationEvent event(Action action, NotificationType type, Long commentId, LocalDateTime occurredAt) {
        return new NotificationEvent(UUID.randomUUID().toString(), action, type, author, actor, post, commentId,
                occurredAt, null);
    }

    private NotificationEvent followEvent(Action action, LocalDateTime occurredAt) {
        return new NotificationEvent(UUID.randomUUID().toString(), action, NotificationType.FOLLOW,
                author, actor, null, null, occurredAt, null);
    }

    private double count(String result) {
        var counter = registry.find("notification.consume.result").tag("result", result).counter();
        return counter == null ? 0 : counter.count();
    }
}
