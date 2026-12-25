package com.example.messages.transaction;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 트랜잭션 안에서 부르면 커밋 뒤에 실행하고(롤백되면 실행하지 않는다), 트랜잭션이 없으면 바로 실행한다.
 * 같은 트랜잭션에서 부른 작업은 부른 순서대로 실행된다.
 */
public final class AfterCommit {

    private AfterCommit() {
    }

    public static void run(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
