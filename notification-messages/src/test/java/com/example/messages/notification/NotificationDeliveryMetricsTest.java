package com.example.messages.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.messages.notification.NotificationDeliveryMetrics.Stage;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.LocalDateTime;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class NotificationDeliveryMetricsTest {

    private final MeterRegistry registry = new SimpleMeterRegistry();
    private final NotificationDeliveryMetrics metrics = new NotificationDeliveryMetrics(registry);

    @Test
    @DisplayName("단계마다 같은 이름에 stage 태그만 달리해 따로 기록한다")
    void 단계별로_따로_기록한다() {
        metrics.record(Stage.SAVED, LocalDateTime.now().minusNanos(40_000_000));

        assertThat(timer("saved").count()).isEqualTo(1);
        assertThat(timer("saved").totalTime(TimeUnit.MILLISECONDS)).isGreaterThanOrEqualTo(40);
        assertThat(timer("picked").count()).isZero();
        assertThat(timer("pushed").count()).isZero();
    }

    @Test
    @DisplayName("p95를 10ms 단위로 구분할 수 있도록 100ms까지 10ms 간격으로 구간을 둔다")
    void 구간이_10ms_간격이다() {
        metrics.record(Stage.PICKED, LocalDateTime.now());

        var bounds = java.util.Arrays.stream(timer("picked").takeSnapshot().histogramCounts())
                .map(b -> (long) b.bucket(TimeUnit.MILLISECONDS))
                .toList();

        assertThat(bounds).contains(10L, 20L, 30L, 40L, 50L, 60L, 70L, 80L, 90L, 100L);
    }

    private Timer timer(String stage) {
        return registry.get("notification.delivery.latency").tag("stage", stage).timer();
    }
}
