package com.example.sns.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.messages.member.MemberTopic;
import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.notification.NotificationDeliveryMetrics.Stage;
import com.example.messages.notification.NotificationTopic;
import com.example.sns.entity.Outbox;
import com.example.sns.repository.OutboxRepository;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Limit;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.TransactionTemplate;

class OutboxRelayTest {

    private final OutboxRepository outbox = mock(OutboxRepository.class);
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final NotificationDeliveryMetrics metrics = mock(NotificationDeliveryMetrics.class);
    private final OutboxRelay relay = new OutboxRelay(outbox, kafka, mock(TransactionTemplate.class), metrics);

    @Test
    @DisplayName("행에 적힌 토픽으로 보내고, 알림 토픽 행만 꺼낸 시점을 기록한다")
    void 토픽별로_보내고_알림만_기록한다() {
        LocalDateTime createdAt = LocalDateTime.now().minusSeconds(1);
        pending(row(NotificationTopic.NAME, "n1", createdAt), row(MemberTopic.NAME, "m1", createdAt.minusSeconds(1)));
        succeed();

        relay.relayPending();

        verify(kafka).send(record(NotificationTopic.NAME, "n1"));
        verify(kafka).send(record(MemberTopic.NAME, "m1"));
        verify(metrics).record(Stage.PICKED, createdAt);
        org.mockito.Mockito.verifyNoMoreInteractions(metrics);
    }

    @Test
    @DisplayName("요청 ID가 없는 행은 헤더 없이 보낸다")
    void 요청_ID가_없으면_헤더가_없다() {
        pending(row(NotificationTopic.NAME, "n1", LocalDateTime.now()));
        succeed();

        assertThat(relay.relayPending()).isEqualTo(1);

        verify(kafka).send(org.mockito.ArgumentMatchers.<ProducerRecord<String, String>>argThat(
                sent -> !sent.headers().iterator().hasNext()));
    }

    @Test
    @DisplayName("회원 이벤트만 있으면 알림 지연 메트릭을 건드리지 않는다")
    void 회원_이벤트는_기록하지_않는다() {
        pending(row(MemberTopic.NAME, "m1", LocalDateTime.now()));
        succeed();

        relay.relayPending();

        verifyNoInteractions(metrics);
    }

    @Test
    @DisplayName("실패한 행과 토픽, 키가 모두 같은 뒤 행만 미룬다")
    void 토픽과_키가_같은_행만_미룬다() {
        LocalDateTime now = LocalDateTime.now();
        pending(row(NotificationTopic.NAME, "n1", now), row(NotificationTopic.NAME, "n2", now),
                row(MemberTopic.NAME, "m1", now));
        succeed();
        // 보내는 순간 실패해 있으면 릴레이가 거기서 차례를 멈추므로, 응답이 늦게 실패로 오게 한다
        when(kafka.send(record(NotificationTopic.NAME, "n1"))).thenReturn(CompletableFuture.supplyAsync(() -> {
            throw new TimeoutException("일시 장애");
        }, CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS)));

        assertThat(relay.relayPending()).isEqualTo(1);   // 같은 키 7이어도 회원 이벤트는 처리됨
    }

    @Test
    @DisplayName("꽉 찬 배치라도 전송이 실패한 행이 있으면 다음 배치를 시작하지 않는다")
    void 전송이_실패하면_이어서_보내지_않는다() {
        pending(fullBatch());
        succeed();
        when(kafka.send(record(NotificationTopic.NAME, "n0"))).thenReturn(CompletableFuture.supplyAsync(() -> {
            throw new TimeoutException("일시 장애");
        }, CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS)));

        relay.relayBacklog();

        verify(outbox, times(1)).findPending(any(Limit.class));
    }

    @Test
    @DisplayName("제한 시간이 지나면 배치가 꽉 찼어도 다음 배치를 시작하지 않는다")
    void 제한_시간이_지나면_이어서_보내지_않는다() {
        pending(fullBatch());
        succeed();

        relay.relayBacklog(Duration.ZERO);

        verify(outbox, times(1)).findPending(any(Limit.class));
    }

    /** 키는 모든 행이 7이다 */
    private static ProducerRecord<String, String> record(String topic, String value) {
        return argThat(sent -> sent != null && sent.topic().equals(topic) && sent.key().equals("7")
                && sent.value().equals(value));
    }

    private static Outbox[] fullBatch() {
        LocalDateTime now = LocalDateTime.now();
        return IntStream.range(0, OutboxRelay.BATCH_SIZE)
                .mapToObj(i -> row(NotificationTopic.NAME, "n" + i, now))
                .toArray(Outbox[]::new);
    }

    private void pending(Outbox... rows) {
        when(outbox.findPending(any(Limit.class))).thenReturn(List.of(rows));
    }

    @SuppressWarnings("unchecked")
    private void succeed() {
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
    }

    private static Outbox row(String topic, String payload, LocalDateTime createdAt) {
        return new Outbox(topic, payload, 7L, payload, createdAt, null);
    }
}
