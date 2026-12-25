package com.example.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;

import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.Action;
import com.example.messages.notification.NotificationEvent.DeletedTarget;
import com.example.messages.notification.NotificationEvent.DeletedTarget.Kind;
import com.example.messages.notification.NotificationType;
import com.example.messages.push.PushPublisher;
import com.example.notification.entity.DeletedNotificationTarget;
import com.example.notification.entity.Notification;
import com.example.notification.entity.ProcessedNotificationEvent;
import com.example.notification.repository.DeletedNotificationTargetRepository;
import com.example.notification.repository.NotificationLatestActionRepository;
import com.example.notification.repository.NotificationRepository;
import com.example.notification.repository.ProcessedNotificationEventRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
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

    @MockitoBean
    private PushPublisher pushPublisher;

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
    @DisplayName("저장된 알림을 한 배치에서 취소하고 다시 좋아요하면 하나 남는다")
    void 저장된_알림의_취소와_재좋아요() {
        notificationService.apply(like(Action.CREATE, T1));

        notificationService.applyAll(List.of(like(Action.CANCEL, T2), like(Action.CREATE, T3)));

        assertThat(notificationRepository.findAll()).hasSize(1);
    }

    @Test
    @DisplayName("이미 처리한 eventId는 배치에서도 건너뛴다")
    void 저장된_eventId의_중복() {
        NotificationEvent comment = event(Action.CREATE, NotificationType.COMMENT, 2L, T1);
        notificationService.apply(comment);
        double before = duplicateCount();

        notificationService.applyAll(List.of(comment, like(Action.CREATE, T1)));

        assertThat(notificationRepository.findAll()).hasSize(2);
        assertThat(duplicateCount() - before).isEqualTo(1);
    }

    @Test
    @DisplayName("저장된 마지막 행동보다 옛 이벤트는 배치에서도 버린다")
    void 저장된_행동보다_옛_이벤트() {
        notificationService.apply(like(Action.CANCEL, T3));

        notificationService.applyAll(List.of(like(Action.CREATE, T1), like(Action.CREATE, T2)));

        assertThat(notificationRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("팔로우, 좋아요, 같은 사람의 다른 글 좋아요는 서로 섞이지 않는다")
    void 키가_다른_알림은_섞이지_않는다() {
        notificationService.applyAll(List.of(follow(Action.CREATE, T1), postLike(10L, Action.CREATE, T1)));

        notificationService.applyAll(List.of(
                postLike(11L, Action.CREATE, T2), follow(Action.CANCEL, T2), postLike(12L, Action.CANCEL, T2)));

        assertThat(notificationRepository.findAll()).extracting(Notification::getPostId)
                .containsExactlyInAnyOrder(10L, 11L);
    }

    @Test
    @DisplayName("한 배치에서 eventId만 다른 같은 좋아요가 두 번 오면 알림은 하나다")
    void 배치_안의_같은_좋아요() {
        notificationService.applyAll(List.of(like(Action.CREATE, T1), like(Action.CREATE, T2)));

        assertThat(notificationRepository.findAll()).hasSize(1);
    }

    @Test
    @DisplayName("배치 가운데의 글 삭제는 앞의 알림을 지우고 뒤의 같은 글만 건너뛰며, 뒤에서 바꾼 마지막 행동도 저장된다")
    void 배치_가운데의_삭제() {
        notificationService.apply(postLike(11L, Action.CREATE, T1));

        notificationService.applyAll(List.of(
                postLike(10L, Action.CREATE, T1),
                postLike(11L, Action.CANCEL, T2),
                NotificationEvent.targetDeleted(Kind.POST, 10L),
                postLike(10L, Action.CREATE, T3),
                postLike(12L, Action.CREATE, T3),
                postLike(11L, Action.CREATE, T3)));

        assertThat(notificationRepository.findAll()).extracting(Notification::getPostId)
                .containsExactlyInAnyOrder(11L, 12L);
        assertThat(latestActionRepository.findById("POST_LIKE:1:2:11").orElseThrow()).satisfies(latest -> {
            assertThat(latest.getAction()).isEqualTo(Action.CREATE);
            assertThat(latest.getOccurredAt()).isEqualTo(T3);
        });
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4, 5})
    @DisplayName("무작위 이벤트 열을 배치로 반영한 결과와 한 건씩 반영한 결과가 같다")
    void 배치와_건별의_결과가_같다(long seed) {
        List<NotificationEvent> events = randomEvents(seed);
        Result oneByOne = applyAndCollect(() -> events.forEach(notificationService::apply));
        tearDown();

        Result batched = applyAndCollect(() -> {
            Random random = new Random(seed);
            for (int from = 0, to; from < events.size(); from = to) {
                to = Math.min(events.size(), from + 1 + random.nextInt(50));
                notificationService.applyAll(events.subList(from, to));
            }
        });

        assertThat(batched).isEqualTo(oneByOne);
    }

    private static List<NotificationEvent> randomEvents(long seed) {
        Random random = new Random(seed);
        List<NotificationEvent> events = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            int roll = random.nextInt(100);
            if (roll < 10 && !events.isEmpty()) {
                events.add(events.get(random.nextInt(events.size())));
                continue;
            }
            String eventId = seed + "-" + i;
            LocalDateTime occurredAt = T1.plusSeconds(i - random.nextInt(30));
            if (roll < 14) {
                Kind kind = Kind.values()[random.nextInt(Kind.values().length)];
                long id = switch (kind) {
                    case USER -> 4;
                    case POST -> 10 + random.nextInt(3);
                    case COMMENT -> 100 + random.nextInt(5);
                };
                events.add(new NotificationEvent(eventId, Action.TARGET_DELETED, null, null, null, null, null,
                        occurredAt, new DeletedTarget(kind, id)));
                continue;
            }
            NotificationType type = NotificationType.values()[random.nextInt(NotificationType.values().length)];
            Action action = type.isCancellable() && random.nextBoolean() ? Action.CANCEL : Action.CREATE;
            Long postId = type == NotificationType.FOLLOW ? null : 10L + random.nextInt(3);
            Long commentId = type.isCancellable() ? null : 100L + random.nextInt(5);
            events.add(new NotificationEvent(eventId, action, type, 1L + random.nextInt(2), 1L + random.nextInt(4),
                    postId, commentId, occurredAt, null));
        }
        return events;
    }

    private Result applyAndCollect(Runnable apply) {
        clearInvocations(pushPublisher);
        long saved = savedCount();
        List<Double> consumed = consumedCounts();

        apply.run();

        List<Double> consumedAfter = consumedCounts();
        return new Result(
                sorted(notificationRepository.findAll().stream().map(n -> n.getRecipientId() + ":" + n.getActorId()
                        + ":" + n.getType() + ":" + n.getPostId() + ":" + n.getCommentId())),
                sorted(latestActionRepository.findAll().stream()
                        .map(a -> a.getId() + " " + a.getAction() + " " + a.getOccurredAt())),
                sorted(processedEventRepository.findAll().stream().map(ProcessedNotificationEvent::getId)),
                sorted(deletedTargetRepository.findAll().stream().map(DeletedNotificationTarget::getId)),
                sorted(mockingDetails(pushPublisher).getInvocations().stream()
                        .map(invocation -> Arrays.toString(invocation.getArguments()))),
                savedCount() - saved,
                IntStream.range(0, consumed.size()).mapToObj(i -> consumedAfter.get(i) - consumed.get(i)).toList());
    }

    private static List<String> sorted(Stream<String> values) {
        return values.sorted().toList();
    }

    private List<Double> consumedCounts() {
        return Stream.of("duplicate", "stale", "skipped")
                .map(result -> registry.get("notification.consume.result").tag("result", result).counter().count())
                .toList();
    }

    private record Result(List<String> notifications, List<String> latestActions, List<String> processed,
                          List<String> deletedTargets, List<String> pushes, long saved, List<Double> consumed) {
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

    private NotificationEvent follow(Action action, LocalDateTime occurredAt) {
        return new NotificationEvent(UUID.randomUUID().toString(), action, NotificationType.FOLLOW, 1L, 2L, null, null,
                occurredAt, null);
    }

    private NotificationEvent postLike(Long postId, Action action, LocalDateTime occurredAt) {
        return new NotificationEvent(UUID.randomUUID().toString(), action, NotificationType.POST_LIKE, 1L, 2L, postId,
                null, occurredAt, null);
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
