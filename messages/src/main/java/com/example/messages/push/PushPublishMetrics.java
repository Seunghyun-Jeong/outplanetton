package com.example.messages.push;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;

/**
 * 푸시 발행 결과 메트릭. 발행은 알림 앱과 DM 앱이 하므로 여기 두고, 받은 결과와 지연, 세션 수는 소켓이 있는 본 앱의
 * PushMetrics가 센다. 이름은 notification.* 처럼 push.* 로 맞춘다.
 */
public class PushPublishMetrics {

    public enum PublishResult {
        OK,
        /** Redis에 못 보냈다. 푸시는 잃어도 되는 신호라 요청은 실패시키지 않고 이 건수만 올린다 */
        FAILED;

        String tag() {
            return name().toLowerCase();
        }
    }

    static final String PUBLISH_NAME = "push.publish";

    private final Map<PublishResult, Counter> published = new EnumMap<>(PublishResult.class);

    public PushPublishMetrics(MeterRegistry registry) {
        for (PublishResult result : PublishResult.values()) {
            published.put(result, Counter.builder(PUBLISH_NAME)
                    .tag("result", result.tag())
                    .description("Redis로 발행한 푸시 수")
                    .register(registry));
        }
    }

    public void published(PublishResult result) {
        published.get(result).increment();
    }
}
