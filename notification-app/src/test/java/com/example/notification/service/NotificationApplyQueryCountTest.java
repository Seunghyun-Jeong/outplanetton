package com.example.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.util.stream.LongStream;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/**
 * 반영 한 건에 존재 확인과 중복 확인 쿼리가 붙었으므로, 받는 사람에게 알림이 쌓여도 쿼리 수가 늘지 않는지 확인한다.
 */
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=WARN"
})
@Transactional
class NotificationApplyQueryCountTest {

    private static final int EXISTING = 30;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    @DisplayName("받는 사람에게 알림이 30개 쌓여 있어도 좋아요 한 건을 반영하는 쿼리 수가 같다")
    void 쌓인_알림_수와_무관하게_쿼리_수가_같다() {
        long first = applyLikeFrom(100L);
        for (int i = 1; i < EXISTING; i++) {
            applyLikeFrom(100L + i);
        }
        long last = applyLikeFrom(999L);

        assertThat(last).isEqualTo(first);
    }

    @Test
    @DisplayName("1건, 10건, 50건 배치에서 한 건당 쿼리 수가 같다")
    void 배치가_커져도_한_건당_쿼리_수가_같다() {
        long single = applyLikes(1000L, 1);

        assertThat(applyLikes(2000L, 10)).isEqualTo(single * 10);
        assertThat(applyLikes(3000L, 50)).isEqualTo(single * 50);
    }

    private long applyLikes(long firstLikerId, int size) {
        entityManager.flush();
        entityManager.clear();
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        notificationService.applyAll(LongStream.range(firstLikerId, firstLikerId + size)
                .mapToObj(likerId -> NotificationEvent.created(1L, likerId, NotificationType.POST_LIKE, 10L))
                .toList());
        entityManager.flush();

        return statistics.getPrepareStatementCount();
    }

    private long applyLikeFrom(Long likerId) {
        entityManager.flush();
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        notificationService.apply(NotificationEvent.created(1L, likerId, NotificationType.POST_LIKE, 10L));
        entityManager.flush();

        return statistics.getPrepareStatementCount();
    }
}
