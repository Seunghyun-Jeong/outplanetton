package com.example.sns.service;

import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 테스트 도중에 끼어들면 결과가 흔들려 테스트에서는 photo.deletion.scheduler.enabled=false로 끈다 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "photo.deletion.scheduler.enabled", havingValue = "true", matchIfMissing = true)
public class PhotoDeletionScheduler {

    private final PhotoDeletionService photoDeletionService;

    @Scheduled(fixedDelay = 60_000)
    @SchedulerLock(name = "photoDeletion", lockAtMostFor = "PT1M")
    public void deletePending() {
        photoDeletionService.deletePending();
    }
}
