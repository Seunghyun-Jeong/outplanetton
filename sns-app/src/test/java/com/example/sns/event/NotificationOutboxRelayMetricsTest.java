package com.example.sns.event;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.notification.NotificationDeliveryMetrics.Stage;
import com.example.sns.entity.NotificationOutbox;
import com.example.sns.repository.NotificationOutboxRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Limit;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.TransactionTemplate;

class NotificationOutboxRelayMetricsTest {

    @Test
    @DisplayName("릴레이가 줄을 꺼내면 줄이 생긴 시각부터 꺼낸 시점까지를 기록한다")
    @SuppressWarnings("unchecked")
    void 꺼낸_시점을_기록한다() {
        NotificationOutboxRepository outbox = mock(NotificationOutboxRepository.class);
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        NotificationDeliveryMetrics metrics = mock(NotificationDeliveryMetrics.class);
        LocalDateTime createdAt = LocalDateTime.now().minusSeconds(1);
        NotificationOutbox row = new NotificationOutbox("e1", 7L, "{}", createdAt);
        when(outbox.findPending(any(Limit.class))).thenReturn(List.of(row));
        when(kafka.send(anyString(), eq("7"), anyString()))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        new NotificationOutboxRelay(outbox, kafka, mock(TransactionTemplate.class), metrics).relayPending();

        verify(metrics).record(Stage.PICKED, createdAt);
    }
}
