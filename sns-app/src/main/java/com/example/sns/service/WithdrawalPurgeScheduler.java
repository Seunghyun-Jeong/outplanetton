package com.example.sns.service;

import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 테스트에서는 withdrawal.purge.scheduler.enabled=false로 끈다 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "withdrawal.purge.scheduler.enabled", havingValue = "true", matchIfMissing = true)
public class WithdrawalPurgeScheduler {

    private final WithdrawalPurgeService withdrawalPurgeService;

    /**
     * 잠금 15분은 삭제 작업의 시간 상한 10분에 마지막 한 명이 끝날 여유를 더한 값이다.
     * 스케줄러 스레드가 2개라 Outbox 정리(04:30)와 같은 시각에 돌면 그동안 알림 릴레이가 멈춘다. 그래서 05:00에 돈다.
     */
    @Scheduled(cron = "0 0 5 * * *")
    @SchedulerLock(name = "withdrawalPurge", lockAtMostFor = "PT15M")
    public void purgeExpired() {
        withdrawalPurgeService.purgeExpired();
    }
}
