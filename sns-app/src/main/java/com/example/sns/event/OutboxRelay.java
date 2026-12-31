package com.example.sns.event;

import com.example.messages.logging.RequestId;
import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.notification.NotificationTopic;
import com.example.sns.entity.Outbox;
import com.example.messages.notification.NotificationDeliveryMetrics.Stage;
import com.example.sns.repository.OutboxRepository;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.RetriableException;
import org.slf4j.MDC;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.data.domain.Limit;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Outbox에 쌓인 이벤트를 id 순으로 꺼내 행에 적힌 토픽으로 Kafka에 보낸다. 반영은 알림 앱의 NotificationEventConsumer와
 * DM의 DmMemberEventConsumer, DmBlockEventConsumer가 한다.
 * "처리됨"은 Kafka가 받았다고 답했다는 뜻이다(acks=all이라 복제본까지 적힌 뒤).
 *
 * 한 배치를 먼저 모두 보내 놓고 응답을 한꺼번에 기다린다. 행마다 응답을 기다리면 배치 하나에
 * 왕복 시간이 200번 쌓이고, 프로듀서가 여러 행을 한 요청으로 묶어 보낼 기회도 없어진다.
 *
 * 실패하면 토픽과 키가 모두 같은 뒤 행은 이미 Kafka에 들어갔더라도 "처리됨"으로 적지 않고 다음 차례에 다시 보낸다.
 * 좋아요(A)가 실패하고 취소(B)만 들어갔다면, 다음 차례에 A, B를 다시 보내 파티션에는 B, A, B가 남는다.
 * 소비자가 끝까지 읽으면 마지막 B가 A를 지우므로 결과가 맞다. 대신 B는 두 번 반영되며,
 * 같은 이벤트를 두 번 받는 일은 서버가 죽을 때도 생기므로 소비자가 걸러 낸다
 * (알림은 eventId로, 회원과 차단 이벤트는 버전으로).
 * 다른 키의 행은 계속 처리해서 한 사람의 실패가 전체를 막지 않게 한다. 토픽까지 보는 이유: 받는 사람 5번의 알림 실패가
 * 회원 5번의 이벤트를 막으면 안 된다.
 *
 * 시도 횟수는 그 행 자체가 문제인 실패(메시지가 너무 큼 등)만 센다. 브로커가 꺼졌거나 응답이 늦은 실패
 * (RetriableException)는 행 탓이 아니어서 세지 않는다. 셌다면 Kafka가 5초만 멈춰도 쌓인 행이 모두 실패로 확정된다.
 * MAX_ATTEMPTS번 실패한 행은 실패로 확정해 더 시도하지 않는다(그래야 그 키의 뒤 행이 풀린다).
 *
 * 이 클래스는 서버 여러 대에서 동시에 돌면 같은 행을 두 번 보내고 순서도 섞인다.
 * 그래서 주기 실행은 OutboxScheduler가 ShedLock으로 한 대에서만 돌린다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxRelay {

    /**
     * 한 번에 꺼낼 행 수. 수만 MAU에서 알림 이벤트는 많아야 초당 수십 건으로 추정해 넉넉히 잡았다.
     * 순간적으로 몰려 이보다 많이 쌓이면 relayBacklog가 이어서 보낸다.
     */
    static final int BATCH_SIZE = 200;

    /**
     * 이 시간이 지나면 새 배치를 시작하지 않는다. 직전에 시작한 마지막 배치가 최악(max.block.ms 5초 +
     * delivery.timeout.ms 10초)이어도 약 25초라 ShedLock 잠금 30초 안에 끝난다. 잠금을 넘기면 다른 서버가 같은 행을 집어
     * 중복 전송과 순서 섞임이 생긴다.
     */
    private static final Duration BACKLOG_TIME_LIMIT = Duration.ofSeconds(10);

    /** 행 자체의 문제로 이만큼 실패하면 다시 보내도 같다고 보고 포기한다 */
    static final int MAX_ATTEMPTS = 5;

    /** 지운 행 수를 잠금 하나에 묶지 않으려고 끊어서 지운다 */
    private static final int DELETE_CHUNK_SIZE = 1000;

    private final OutboxRepository outboxRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final TransactionTemplate transactionTemplate;
    private final NotificationDeliveryMetrics deliveryMetrics;

    /**
     * 배치가 꽉 차서 나갔으면 밀린 행이 더 있다고 보고 다음 주기를 기다리지 않고 이어서 보낸다.
     * 덜 나갔으면(행이 모자라거나 전송 실패) 멈추고 다음 차례에 맡긴다.
     */
    public void relayBacklog() {
        relayBacklog(BACKLOG_TIME_LIMIT);
    }

    void relayBacklog(Duration timeLimit) {
        long startedAt = System.nanoTime();
        int relayed;
        do {
            relayed = relayPending();
        } while (relayed == BATCH_SIZE && System.nanoTime() - startedAt < timeLimit.toNanos());
    }

    /** 처리 안 된 행을 한 배치 Kafka로 보내고, Kafka가 받은 행 수를 돌려준다 */
    public int relayPending() {
        List<Outbox> pending = outboxRepository.findPending(Limit.of(BATCH_SIZE));
        // Outbox 행의 createdAt은 이벤트의 occurredAt과 같은 값이다. 취소 이벤트도 같은 대기를 거치므로 구분하지 않는다.
        // 알림 지연 메트릭이라 회원 이벤트는 넣지 않는다
        pending.stream()
                .filter(row -> row.getTopic().equals(NotificationTopic.NAME))
                .forEach(row -> deliveryMetrics.record(Stage.PICKED, row.getCreatedAt()));
        List<Sent> sent = send(pending);

        Set<Destination> deferred = new HashSet<>();
        List<Long> acknowledged = new ArrayList<>();
        for (Sent s : sent) {
            Destination destination = new Destination(s.row().getTopic(), s.row().getMessageKey());
            Throwable failure = awaitFailure(s.result());
            if (failure != null) {
                deferred.add(destination);
                try (MDC.MDCCloseable ignored = RequestId.putMdc(s.row().getRequestId())) {
                    recordFailure(s.row().getId(), failure);
                }
            } else if (!deferred.contains(destination)) {
                acknowledged.add(s.row().getId());
            }
        }

        if (!acknowledged.isEmpty()) {
            transactionTemplate.executeWithoutResult(status ->
                    outboxRepository.markProcessed(acknowledged, LocalDateTime.now()));
        }
        return acknowledged.size();
    }

    /**
     * 브로커에 닿지 못하면 send가 토픽 정보를 max.block.ms(5초)만큼 기다리다 KafkaException을 던진다
     * (실제 브로커를 끄고 확인). 그때 남은 행을 계속 보내면 행마다 5초씩 막혀 ShedLock 잠금 시간(30초)을 넘기므로
     * 이번 차례는 거기서 멈춘다. 예외를 실패한 결과로 바꿔 두어야 앞서 보낸 행의 응답도 마저 확인한다.
     * 멈춘 뒤의 행은 보내지 않았으니 다음 차례에 순서대로 나간다.
     */
    private List<Sent> send(List<Outbox> pending) {
        List<Sent> sent = new ArrayList<>();
        for (Outbox row : pending) {
            String key = row.getMessageKey() != null ? row.getMessageKey().toString() : null;
            ProducerRecord<String, String> record = new ProducerRecord<>(row.getTopic(), key, row.getPayload());
            RequestId.write(record.headers(), row.getRequestId());
            CompletableFuture<SendResult<String, String>> result;
            try {
                result = kafkaTemplate.send(record);
            } catch (RuntimeException e) {
                result = CompletableFuture.failedFuture(e);
            }
            sent.add(new Sent(row, result));
            if (result.isCompletedExceptionally()) {
                break;
            }
        }
        return sent;
    }

    /** 응답은 delivery.timeout.ms(10초) 안에 성공이든 실패든 반드시 온다 */
    private Throwable awaitFailure(CompletableFuture<SendResult<String, String>> result) {
        try {
            result.get();
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return e;
        }
    }

    private record Destination(String topic, Long key) {
    }

    private record Sent(Outbox row, CompletableFuture<SendResult<String, String>> result) {
    }

    private void recordFailure(Long rowId, Throwable cause) {
        if (isTransient(cause)) {
            // KafkaException("Send failed")만 찍으면 브로커가 꺼졌는지 토픽이 없는지 구분이 안 돼서 가장 안쪽 원인을 남긴다
            log.warn("Outbox {}번을 Kafka에 보내지 못했다. 다음 차례에 다시 보낸다: {}",
                    rowId, NestedExceptionUtils.getMostSpecificCause(cause).toString());
            return;
        }
        transactionTemplate.executeWithoutResult(status ->
                outboxRepository.findById(rowId).ifPresent(row -> {
                    boolean gaveUp = row.recordFailure(cause.toString(), MAX_ATTEMPTS, LocalDateTime.now());
                    if (gaveUp) {
                        log.warn("Outbox {}번을 {}번 실패해 포기한다: {}", rowId, MAX_ATTEMPTS, cause.toString());
                    }
                }));
    }

    /** KafkaTemplate이 프로듀서의 예외를 KafkaProducerException으로 한 번 감싸므로 원인까지 내려가 본다 */
    private boolean isTransient(Throwable cause) {
        for (Throwable t = cause; t != null; t = t.getCause()) {
            if (t instanceof RetriableException || t instanceof InterruptedException) {
                return true;
            }
        }
        return false;
    }

    /** cutoff 전에 처리된 행을 지우고, 지운 행 수를 돌려준다 */
    public int deleteProcessedBefore(LocalDateTime cutoff) {
        int deleted = 0;
        List<Long> ids;
        do {
            ids = outboxRepository.findProcessedIdsBefore(cutoff, Limit.of(DELETE_CHUNK_SIZE));
            if (!ids.isEmpty()) {
                outboxRepository.deleteAllByIdInBatch(ids);
                deleted += ids.size();
            }
        } while (ids.size() == DELETE_CHUNK_SIZE);
        return deleted;
    }
}
