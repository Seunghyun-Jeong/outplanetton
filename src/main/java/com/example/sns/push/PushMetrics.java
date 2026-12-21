package com.example.sns.push;

import com.example.sns.config.PushSocketHandler;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * 푸시 메트릭. 발행하는 서버(발행 결과)와 받는 서버(받은 결과, 지연, 세션 수)가 한 곳에서 센다.
 * 이름은 notification.* 처럼 push.* 로 맞춘다.
 */
@Component
public class PushMetrics {

    public enum PublishResult {
        OK,
        /** Redis에 못 보냈다. 푸시는 잃어도 되는 신호라 요청은 실패시키지 않고 이 건수만 올린다 */
        FAILED;

        String tag() {
            return name().toLowerCase();
        }
    }

    public enum ReceiveResult {
        /** 이 서버에 받는 사람의 세션이 있어 소켓으로 보냈다 */
        SENT,
        /** 이 서버에는 받는 사람의 세션이 없다. 서버가 여러 대면 대부분의 수신이 여기다 */
        NO_SESSION;

        String tag() {
            return name().toLowerCase();
        }
    }

    static final String PUBLISH_NAME = "push.publish";
    static final String RECEIVE_NAME = "push.receive";
    static final String LATENCY_NAME = "push.delivery.latency";
    static final String SESSIONS_NAME = "push.sessions";
    static final String SUBSCRIBED_NAME = "push.subscribed";

    private static final Duration[] BUCKETS = Stream.of(1, 5, 10, 25, 50, 100, 250, 500, 1000, 2500)
            .map(Duration::ofMillis)
            .toArray(Duration[]::new);

    private final Map<PublishResult, Counter> published = new EnumMap<>(PublishResult.class);
    private final Map<ReceiveResult, Counter> received = new EnumMap<>(ReceiveResult.class);
    private final Timer latency;

    public PushMetrics(MeterRegistry registry, PushSocketHandler socketHandler) {
        for (PublishResult result : PublishResult.values()) {
            published.put(result, Counter.builder(PUBLISH_NAME)
                    .tag("result", result.tag())
                    .description("Redis로 발행한 푸시 수")
                    .register(registry));
        }
        for (ReceiveResult result : ReceiveResult.values()) {
            received.put(result, Counter.builder(RECEIVE_NAME)
                    .tag("result", result.tag())
                    .description("이 서버가 Redis에서 받은 푸시 수")
                    .register(registry));
        }
        latency = Timer.builder(LATENCY_NAME)
                .description("발행부터 소켓 전송까지 걸린 시간(이 서버가 실제로 보낸 것만)")
                .serviceLevelObjectives(BUCKETS)
                .register(registry);
        Gauge.builder(SESSIONS_NAME, socketHandler, PushSocketHandler::sessionCount)
                .description("이 서버에 접속한 소켓 세션 수")
                .register(registry);
    }

    public void published(PublishResult result) {
        published.get(result).increment();
    }

    public void received(ReceiveResult result) {
        received.get(result).increment();
    }

    public void delivered(Duration sincePublished) {
        latency.record(sincePublished);
    }
}
