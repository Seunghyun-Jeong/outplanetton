package com.example.sns.event;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.Map;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * 알림이 생긴 순간(NotificationEvent.occurredAt)부터 각 단계까지 걸린 시간을 잰다.
 * Outbox 줄의 createdAt도 같은 값이라 "발생"은 어디서 재든 같은 기준이다.
 *
 * 이름 하나에 stage 태그만 달리한다. 단계끼리 같은 그래프에 겹쳐 그리고, 단계 사이 차이로 어디서 늦는지 보려는 것이다.
 */
@Component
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

    static final String NAME = "notification.delivery.latency";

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

    public NotificationDeliveryMetrics(MeterRegistry registry) {
        for (Stage stage : Stage.values()) {
            timers.put(stage, Timer.builder(NAME)
                    .tag("stage", stage.tag())
                    .description("알림이 생긴 시점부터 각 단계까지 걸린 시간")
                    .serviceLevelObjectives(BUCKETS)
                    .register(registry));
        }
    }

    public void record(Stage stage, LocalDateTime occurredAt) {
        timers.get(stage).record(Duration.between(occurredAt, LocalDateTime.now()));
    }
}
