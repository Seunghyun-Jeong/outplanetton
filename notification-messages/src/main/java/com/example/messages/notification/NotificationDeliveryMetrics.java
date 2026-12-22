package com.example.messages.notification;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.Map;
import java.util.stream.LongStream;
import java.util.stream.Stream;

/**
 * 알림이 생긴 순간(NotificationEvent.occurredAt)부터 각 단계까지 걸린 시간을 잰다.
 * Outbox 줄의 createdAt도 같은 값이라 "발생"은 어디서 재든 같은 기준이다.
 *
 * 이름 하나에 stage 태그만 달리한다. 단계끼리 같은 그래프에 겹쳐 그리고, 단계 사이 차이로 어디서 늦는지 보려는 것이다.
 *
 * 소비자가 알림을 반영하지 않고 넘긴 건수(소비 결과), 재시도 횟수, DLT로 보낸 건수도 여기서 센다.
 * DLT 건수가 0보다 크면 사람이 봐야 하는 메시지가 생겼다는 뜻이라 경보를 걸 대상이다.
 *
 * 두 앱이 @Import로 등록한다. 꺼냄(PICKED)과 푸시(PUSHED)는 본 앱, 저장(SAVED)과 소비 결과는 알림 앱이 기록한다.
 * 단계를 겹쳐 보려면 이름과 구간이 같아야 해서 한 곳에 둔다. 각 앱이 기록하지 않는 항목은 0으로 나온다.
 */
public class NotificationDeliveryMetrics {

    public enum Stage {
        /** 릴레이가 Outbox 줄을 꺼낸 시점. 폴링 간격만큼의 대기가 여기 든다 */
        PICKED,
        /** 알림을 DB에 저장한 직후 */
        SAVED,
        /** 접속 중인 받는 사람에게 푸시를 실제로 보낸 직후 */
        PUSHED;

        String tag() {
            return name().toLowerCase();
        }
    }

    /** 소비자가 알림을 만들거나 지우지 않고 넘긴 이유 */
    public enum ConsumeResult {
        /** 이미 반영한 eventId */
        DUPLICATE,
        /** 같은 키의 더 늦은 행동이 이미 반영돼 있어 버린 오래된 이벤트 */
        STALE,
        /** 글, 댓글, 사용자가 이미 지워져 반영할 필요가 없어진 이벤트 */
        SKIPPED;

        String tag() {
            return name().toLowerCase();
        }
    }

    static final String NAME = "notification.delivery.latency";
    static final String RESULT_NAME = "notification.consume.result";
    static final String RETRY_NAME = "notification.consume.retry";
    static final String DLT_NAME = "notification.consume.dlt";

    /**
     * p95와 p99를 10ms 단위로 읽으려고 100ms까지는 10ms 간격으로 둔다. 평소 지연은 폴링 때문에 1초 안쪽이고
     * 몰릴 때는 수 초까지 늘어나므로 그 뒤는 간격을 벌려 구간 수를 줄인다.
     * publishPercentileHistogram은 구간을 2의 거듭제곱 비율로 잡아 10ms 단위가 안 나와서 쓰지 않는다.
     */
    private static final Duration[] BUCKETS = Stream.of(
                    LongStream.of(1, 5),
                    LongStream.rangeClosed(1, 10).map(i -> i * 10),
                    LongStream.rangeClosed(3, 20).map(i -> i * 50),
                    LongStream.rangeClosed(5, 12).map(i -> i * 250),
                    LongStream.of(4000, 5000, 7500, 10000, 15000, 20000, 30000))
            .flatMapToLong(s -> s)
            .mapToObj(Duration::ofMillis)
            .toArray(Duration[]::new);

    private final Map<Stage, Timer> timers = new EnumMap<>(Stage.class);
    private final Map<ConsumeResult, Counter> results = new EnumMap<>(ConsumeResult.class);
    private final Counter retries;
    private final Counter deadLetters;

    public NotificationDeliveryMetrics(MeterRegistry registry) {
        for (Stage stage : Stage.values()) {
            timers.put(stage, Timer.builder(NAME)
                    .tag("stage", stage.tag())
                    .description("알림이 생긴 시점부터 각 단계까지 걸린 시간")
                    .serviceLevelObjectives(BUCKETS)
                    .register(registry));
        }
        for (ConsumeResult result : ConsumeResult.values()) {
            results.put(result, Counter.builder(RESULT_NAME)
                    .tag("result", result.tag())
                    .description("알림을 반영하지 않고 넘긴 이벤트 수")
                    .register(registry));
        }
        retries = Counter.builder(RETRY_NAME)
                .description("소비 중 오류로 같은 메시지를 다시 시도한 횟수")
                .register(registry);
        deadLetters = Counter.builder(DLT_NAME)
                .description("끝내 반영하지 못해 DLT로 보낸 메시지 수")
                .register(registry);
    }

    public void record(Stage stage, LocalDateTime occurredAt) {
        timers.get(stage).record(Duration.between(occurredAt, LocalDateTime.now()));
    }

    public void consumed(ConsumeResult result) {
        results.get(result).increment();
    }

    public void retried() {
        retries.increment();
    }

    public void deadLettered() {
        deadLetters.increment();
    }
}
