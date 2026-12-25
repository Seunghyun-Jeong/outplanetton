package com.example.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;

import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.Action;
import com.example.messages.notification.NotificationType;
import com.example.notification.entity.Notification;
import com.example.notification.repository.DeletedNotificationTargetRepository;
import com.example.notification.repository.NotificationLatestActionRepository;
import com.example.notification.repository.NotificationRepository;
import com.example.notification.repository.ProcessedNotificationEventRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** 여러 이벤트를 한 트랜잭션으로 반영할 때도 건별 규칙이 같고, 실패하면 통째로 롤백되는지 확인한다 */
@SpringBootTest
class NotificationBatchApplyTest {

    private static final LocalDateTime T1 = LocalDateTime.of(2026, 12, 20, 10, 0, 0);
    private static final LocalDateTime T2 = T1.plusSeconds(1);
    private static final LocalDateTime T3 = T1.plusSeconds(2);

    @Autowired
    private NotificationService notificationService;

    @MockitoSpyBean
    private NotificationRepository notificationRepository;

    @Autowired
    private ProcessedNotificationEventRepository processedEventRepository;

    @Autowired
    private NotificationLatestActionRepository latestActionRepository;

    @Autowired
    private DeletedNotificationTargetRepository deletedTargetRepository;

    @Autowired
    private MeterRegistry registry;

    @AfterEach
    void tearDown() {
        notificationRepository.deleteAll();
        processedEventRepository.deleteAll();
        latestActionRepository.deleteAll();
        deletedTargetRepository.deleteAll();
    }

    @Test
    @DisplayName("한 배치에 같은 eventId가 두 번 있으면 알림은 하나다")
    void 배치_안의_중복() {
        NotificationEvent comment = event(Action.CREATE, NotificationType.COMMENT, 2L, T1);

        notificationService.applyAll(List.of(comment, comment));

        assertThat(notificationRepository.findAll()).hasSize(1);
    }

    @Test
    @DisplayName("한 배치의 좋아요, 취소는 알림이 남지 않는다")
    void 배치_안의_좋아요와_취소() {
        notificationService.applyAll(List.of(like(Action.CREATE, T1), like(Action.CANCEL, T2)));

        assertThat(notificationRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("한 배치의 좋아요, 취소, 좋아요는 알림이 하나 남는다")
    void 배치_안의_다시_좋아요() {
        notificationService.applyAll(List.of(
                like(Action.CREATE, T1), like(Action.CANCEL, T2), like(Action.CREATE, T3)));

        assertThat(notificationRepository.findAll()).hasSize(1);
    }

    @Test
    @DisplayName("한 배치에서 취소보다 이른 좋아요가 뒤에 오면 버린다")
    void 배치_안의_늦게_온_좋아요() {
        notificationService.applyAll(List.of(like(Action.CANCEL, T2), like(Action.CREATE, T1)));

        assertThat(notificationRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("배치 중간에 실패하면 아무것도 저장되지 않고 저장과 소비 결과 메트릭도 늘지 않는다")
    void 실패하면_통째로_롤백된다() {
        NotificationEvent first = event(Action.CREATE, NotificationType.COMMENT, 2L, T1);
        NotificationEvent poison = event(Action.CREATE, NotificationType.COMMENT, 3L, T1);
        doThrow(new IllegalStateException("저장 실패")).when(notificationRepository)
                .save(argThat((Notification n) -> n != null && n.getActorId() == 3L));
        long savedBefore = savedCount();
        double duplicatesBefore = duplicateCount();

        assertThatThrownBy(() -> notificationService.applyAll(List.of(first, first, poison)))
                .hasMessageContaining("저장 실패");

        assertThat(notificationRepository.findAll()).isEmpty();
        assertThat(processedEventRepository.findAll()).isEmpty();
        assertThat(savedCount()).isEqualTo(savedBefore);
        assertThat(duplicateCount()).isEqualTo(duplicatesBefore);
    }

    private NotificationEvent like(Action action, LocalDateTime occurredAt) {
        return event(action, NotificationType.POST_LIKE, 2L, occurredAt);
    }

    private NotificationEvent event(Action action, NotificationType type, Long actorId, LocalDateTime occurredAt) {
        return new NotificationEvent(UUID.randomUUID().toString(), action, type, 1L, actorId, 10L, null,
                occurredAt, null);
    }

    private long savedCount() {
        return registry.get("notification.delivery.latency").tag("stage", "saved").timer().count();
    }

    private double duplicateCount() {
        return registry.get("notification.consume.result").tag("result", "duplicate").counter().count();
    }
}
