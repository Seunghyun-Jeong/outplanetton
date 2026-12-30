package com.example.sns.push;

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
 * 받는 서버의 푸시 메트릭(받은 결과, 지연, 세션 수). 발행 결과는 알림 앱도 발행하므로
 * 메시지 형식 모듈의 PushPublishMetrics가 센다. 이름은 notification.* 처럼 push.* 로 맞춘다.
 */
@Component
public class PushMetrics {

    public enum ReceiveResult {
        /** 이 서버에 받는 사람의 세션이 있어 소켓으로 보냈다(소켓 닫기 신호면 닫았다) */
        SENT,
        /** 같은 사람의 배지 신호가 이미 대기 중이라 합쳤다. 대기 중인 것을 셀 때 이 알림도 들어간다 */
        MERGED,
        /** 이 서버에는 받는 사람의 세션이 없다. 서버가 여러 대면 대부분의 수신이 여기다 */
        NO_SESSION,
        /** 알림 배지 대기열이 가득 차 버렸다. 알림 앱이 느리거나 신호가 몰린 것이다 */
        DROPPED;

        String tag() {
            return name().toLowerCase();
        }
    }

    static final String RECEIVE_NAME = "push.receive";
    static final String LATENCY_NAME = "push.delivery.latency";
    static final String SESSIONS_NAME = "push.sessions";
    static final String SUBSCRIBED_NAME = "push.subscribed";

    private static final Duration[] BUCKETS = Stream.of(1, 5, 10, 25, 50, 100, 250, 500, 1000, 2500)
            .map(Duration::ofMillis)
            .toArray(Duration[]::new);

    private final Map<ReceiveResult, Counter> received = new EnumMap<>(ReceiveResult.class);
    private final Timer latency;

    public PushMetrics(MeterRegistry registry, PushSocketHandler socketHandler) {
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

    public void received(ReceiveResult result) {
        received.get(result).increment();
    }

    public void delivered(Duration sincePublished) {
        latency.record(sincePublished);
    }
}
