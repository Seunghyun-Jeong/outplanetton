package com.example.notification.event;

import com.example.notification.repository.DeletedNotificationTargetRepository;
import com.example.notification.repository.NotificationLatestActionRepository;
import com.example.notification.repository.ProcessedNotificationEventRepository;
import java.time.Duration;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 소비 기록을 주기적으로 지운다 */
@Component
@RequiredArgsConstructor
public class NotificationRecordCleanupScheduler {

    /**
     * 처리한 이벤트, 마지막 행동, 지워진 대상 기록을 이 기간 동안 남긴다. DLT 보관 기간(docker-compose.yml의 retention.ms)과 같다.
     * DLT에서 다시 보낼 수 있는 동안은 같은 이벤트의 중복과 순서, 지워진 대상의 알림 생성을 막아야 해서 그 전에 지우면 안 된다.
     */
    private static final Duration RETENTION = Duration.ofDays(14);

    private final ProcessedNotificationEventRepository processedEventRepository;
    private final NotificationLatestActionRepository latestActionRepository;
    private final DeletedNotificationTargetRepository deletedTargetRepository;

    /** 서버가 여러 대여도 한 대만 지운다. 벌크 DELETE 한 번이라 같은 줄을 두 번 지워도 결과는 같지만 DB 부하를 나누지 않으려는 것이다 */
    @Scheduled(cron = "0 40 4 * * *")
    @SchedulerLock(name = "notificationConsumptionCleanup", lockAtMostFor = "PT10M")
    public void cleanUpConsumptionRecords() {
        LocalDateTime cutoff = LocalDateTime.now().minus(RETENTION);
        processedEventRepository.deleteProcessedBefore(cutoff);
        latestActionRepository.deleteUpdatedBefore(cutoff);
        deletedTargetRepository.deleteDeletedBefore(cutoff);
    }
}
