package com.example.sns.service;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 트랜잭션을 열어 작업을 실행하고, 데드락이면 처음부터 다시 실행한다. 넘기는 작업은 다시 실행해도 되게 쓴다.
 * 데드락이 나면 트랜잭션 전체가 롤백되므로 이미 열린 트랜잭션 안에서는 부르지 않는다
 */
@Component
@RequiredArgsConstructor
public class DeadlockRetry {
    private static final int ATTEMPTS = 3;
    private static final long BASE_BACKOFF_MILLIS = 20;

    private final TransactionTemplate transactionTemplate;

    public <T> T execute(Supplier<T> work) {
        for (int attempt = 1; ; attempt++) {
            try {
                return transactionTemplate.execute(status -> work.get());
            } catch (CannotAcquireLockException e) {
                if (attempt == ATTEMPTS) {
                    throw e;
                }
                backOff(attempt, e);
            }
        }
    }

    /** 데드락에 걸린 요청들이 곧바로 함께 다시 실행하면 또 겹치므로, 시도마다 상한을 두 배로 늘린 랜덤 시간을 기다린다 */
    private void backOff(int attempt, CannotAcquireLockException deadlock) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong((BASE_BACKOFF_MILLIS << (attempt - 1)) + 1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw deadlock;
        }
    }

    public void run(Runnable work) {
        execute(() -> {
            work.run();
            return null;
        });
    }
}
