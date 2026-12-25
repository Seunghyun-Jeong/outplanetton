package com.example.sns.event;

import java.time.Duration;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Outbox 릴레이와 정리를 주기적으로 돌린다.
 * 잠금 이름(notificationOutbox...)은 알림 전용이던 때의 것을 그대로 둔다. 이름을 바꿔 얻는 것이 없고, 실수로 옛 서버와
 * 겹쳐 뜨면 잠금이 따로 잡혀 릴레이가 동시에 돈다.
 *
 * 서버가 여러 대면 모든 서버에서 @Scheduled가 돈다. @SchedulerLock은 DB의 shedlock 테이블에
 * "지금 누가 돌고 있다"를 적어서, 그 테이블을 먼저 잡은 한 대만 실행하고 나머지는 이번 차례를 건너뛰게 한다.
 * 잡은 서버가 죽으면 lockAtMostFor가 지난 뒤 다른 서버가 이어받는다.
 *
 * 한 대만 돌리는 이유: 여러 대가 나눠 처리하면 같은 받는 사람의 좋아요와 취소가 다른 서버로 가서
 * 순서가 뒤집힐 수 있다. 릴레이는 "DB에서 꺼내 Kafka에 넣기"만 하므로 한 대로 충분하고,
 * 여러 대로 나눠 처리하는 일은 Kafka 소비자가 받는 사람 id 키로 순서를 지키며 맡는다.
 *
 * 테스트에서는 notification.outbox.relay.enabled=false로 끄고 릴레이를 직접 부른다.
 * 테스트 도중에 스케줄러가 끼어들면 결과가 흔들리기 때문이다.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "notification.outbox.relay.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxScheduler {

    /** 지난 행을 이 기간 동안 남겨 문의 추적과 지연 측정에 쓴다 */
    private static final Duration RETENTION = Duration.ofDays(7);

    private final OutboxRelay relay;

    /**
     * fixedDelay: 앞 차례가 끝나고 1초 뒤에 다음 차례를 돈다. 한 서버 안에서 차례가 겹치지 않는다.
     * lockAtMostFor 30초: 이보다 오래 걸리면 잠금이 풀려 다른 서버가 같은 행을 집을 수 있다.
     * 한 배치는 Kafka가 멈춰 있어도 send 막힘 5초(max.block.ms) + 응답 대기 10초(delivery.timeout.ms) 안에 끝나도록
     * application.properties에서 프로듀서 시간을 줄여 두었다. 기본값(60초, 120초)이면 잠금 시간을 넘는다.
     * 밀린 배치를 이어서 보내는 한 차례의 상한은 OutboxRelay.relayBacklog가 지킨다.
     */
    @Scheduled(fixedDelay = 1000)
    @SchedulerLock(name = "notificationOutboxRelay", lockAtMostFor = "PT30S")
    public void relayPending() {
        relay.relayBacklog();
    }

    @Scheduled(cron = "0 30 4 * * *")
    @SchedulerLock(name = "notificationOutboxCleanup", lockAtMostFor = "PT10M")
    public void cleanUp() {
        relay.deleteProcessedBefore(LocalDateTime.now().minus(RETENTION));
    }
}
