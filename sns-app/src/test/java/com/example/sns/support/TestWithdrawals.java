package com.example.sns.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.sns.entity.User;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.UserService;
import com.example.sns.service.WithdrawalPurgeService;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 탈퇴 요청부터 유예 기간이 지난 뒤의 삭제까지 */
@Component
public class TestWithdrawals {

    private final UserService userService;
    private final WithdrawalPurgeService withdrawalPurgeService;
    private final UserRepository userRepository;
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;

    public TestWithdrawals(UserService userService, WithdrawalPurgeService withdrawalPurgeService,
                           UserRepository userRepository, JdbcTemplate jdbc, EntityManager entityManager) {
        this.userService = userService;
        this.withdrawalPurgeService = withdrawalPurgeService;
        this.userRepository = userRepository;
        this.jdbc = jdbc;
        this.entityManager = entityManager;
    }

    /** 탈퇴를 요청하고 유예 기간이 지난 것으로 만든다. 지우지는 않는다 */
    public void requestExpired(User user) {
        userService.requestWithdrawal(user.getId());
        requestedDaysAgo(user, User.WITHDRAWAL_GRACE_PERIOD.toDays() + 1);
    }

    /** 요청 시각을 앞으로 당긴다 */
    public void requestedDaysAgo(User user, long days) {
        jdbc.update("update user set withdrawal_requested_at = ? where id = ?",
                LocalDateTime.now().minusDays(days), user.getId());
        // @Transactional 테스트는 읽어 둔 회원이 남아 있어, 다시 읽지 않으면 삭제 작업이 옛 시각을 본다
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            entityManager.refresh(entityManager.find(User.class, user.getId()));
        }
    }

    /** 삭제 작업을 돌린다. 삭제 작업은 실패를 로그로만 남겨서 지워졌는지 여기서 확인한다 */
    public void purge(User user) {
        withdrawalPurgeService.purgeExpired();
        assertThat(userRepository.existsById(user.getId())).isFalse();
    }

    public void withdrawAndPurge(User user) {
        requestExpired(user);
        purge(user);
    }
}
