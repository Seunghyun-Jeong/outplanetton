package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.sns.entity.Notification;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.event.NotificationEvent;
import com.example.sns.repository.PostRepository;
import com.example.sns.support.TestUsers;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.LocalDateTime;
import java.util.UUID;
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
    private PostRepository postRepository;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    @DisplayName("받는 사람에게 알림이 30개 쌓여 있어도 좋아요 한 건을 반영하는 쿼리 수가 같다")
    void 쌓인_알림_수와_무관하게_쿼리_수가_같다() {
        User author = testUsers.create("qauthor");
        Post post = new Post();
        post.setAuthor(author);
        post.setContent("글");
        post.setImageUrl("/uploads/test.png");
        post.setCreatedAt(LocalDateTime.now());
        postRepository.save(post);

        long first = applyLikeFrom(author, post, "qliker0");
        for (int i = 1; i < EXISTING; i++) {
            applyLikeFrom(author, post, "qliker" + i);
        }
        long last = applyLikeFrom(author, post, "qlikerlast");

        assertThat(last).isEqualTo(first);
    }

    private long applyLikeFrom(User author, Post post, String username) {
        User liker = testUsers.create(username);
        entityManager.flush();
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        notificationService.apply(new NotificationEvent(UUID.randomUUID().toString(), NotificationEvent.Action.CREATE,
                Notification.Type.POST_LIKE, author.getId(), liker.getId(), post.getId(), null, LocalDateTime.now(), null));
        entityManager.flush();

        return statistics.getPrepareStatementCount();
    }
}
