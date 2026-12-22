package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sns.entity.Comment;
import com.example.sns.entity.Notification;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.event.NotificationEvent;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.support.TestUsers;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.LocalDateTime;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/** 알림에는 id만 있으므로 목록을 열 때 회원, 글, 댓글의 지금 값을 붙여 주는지 확인한다 */
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=WARN"
})
@AutoConfigureMockMvc
@Transactional
class NotificationListApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private CommentRepository commentRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    @DisplayName("프로필 사진과 댓글 내용은 지금 값이 보인다")
    void 지금_값을_보여_준다() throws Exception {
        User me = testUsers.create("lme");
        User actor = testUsers.create("lactor");
        Post post = createPost(me);
        Comment comment = createComment(post, actor, "처음 내용");
        notificationService.apply(NotificationEvent.created(me, actor, Notification.Type.COMMENT, post, comment));
        entityManager.flush();
        entityManager.clear();

        userRepository.findById(actor.getId()).orElseThrow().setProfileImageUrl("/uploads/new.png");
        commentRepository.findById(comment.getId()).orElseThrow().setContent("고친 내용");

        list(me)
                .andExpect(jsonPath("$.notifications[0].type").value("COMMENT"))
                .andExpect(jsonPath("$.notifications[0].actorUsername").value("lactor"))
                .andExpect(jsonPath("$.notifications[0].actorId").value(actor.getId()))
                .andExpect(jsonPath("$.notifications[0].actorProfileImageUrl").value("/uploads/new.png"))
                .andExpect(jsonPath("$.notifications[0].postId").value(post.getId()))
                .andExpect(jsonPath("$.notifications[0].postImageUrl").value("/uploads/test.png"))
                .andExpect(jsonPath("$.notifications[0].commentContent").value("고친 내용"))
                .andExpect(jsonPath("$.notifications[0].message").value("회원님의 게시글에 댓글을 남겼습니다."))
                .andExpect(jsonPath("$.notifications[0].read").value(false));
    }

    @Test
    @DisplayName("삭제 이벤트가 반영되기 전이라도 지워진 글, 댓글, 보낸 사람의 알림은 빠지고 정지된 사람의 알림은 가려진다")
    void 지워진_대상과_정지된_사람은_빠진다() throws Exception {
        User me = testUsers.create("lme");
        User actor = testUsers.create("lactor");
        User gone = testUsers.create("lgone");
        User suspended = testUsers.create("lbanned");
        Post post = createPost(me);
        Post deletedPost = createPost(me);
        Comment deletedComment = createComment(post, actor, "지울 댓글");
        notificationService.apply(NotificationEvent.created(me, actor, Notification.Type.FOLLOW, null));
        notificationService.apply(NotificationEvent.created(me, actor, Notification.Type.POST_LIKE, deletedPost));
        notificationService.apply(NotificationEvent.created(me, actor, Notification.Type.COMMENT, post, deletedComment));
        notificationService.apply(NotificationEvent.created(me, gone, Notification.Type.FOLLOW, null));
        notificationService.apply(NotificationEvent.created(me, suspended, Notification.Type.FOLLOW, null));
        entityManager.flush();
        entityManager.clear();

        postRepository.deleteById(deletedPost.getId());
        commentRepository.deleteById(deletedComment.getId());
        userRepository.deleteById(gone.getId());
        userRepository.findById(suspended.getId()).orElseThrow()
                .setSuspendedUntil(LocalDateTime.now().plusDays(1));
        entityManager.flush();
        entityManager.clear();

        list(me)
                .andExpect(jsonPath("$.notifications.length()").value(1))
                .andExpect(jsonPath("$.notifications[0].type").value("FOLLOW"))
                .andExpect(jsonPath("$.notifications[0].actorId").value(actor.getId()))
                .andExpect(jsonPath("$.notifications[0].postId").value(nullValue()))
                .andExpect(jsonPath("$.notifications[0].commentContent").value(nullValue()));
    }

    @Test
    @DisplayName("알림이 2개일 때와 10개일 때 목록의 쿼리 수가 같다")
    void 쿼리_수가_늘지_않는다() throws Exception {
        User me = testUsers.create("lme");
        addCommentNotifications(me, 0, 2);
        long few = countQueries(me, 2);

        addCommentNotifications(me, 2, 10);
        long many = countQueries(me, 10);

        assertThat(many).isEqualTo(few);
    }

    /** 보낸 사람, 글, 댓글이 모두 다른 알림이어야 건마다 조회하는 코드가 드러난다 */
    private void addCommentNotifications(User me, int from, int to) {
        for (int i = from; i < to; i++) {
            User actor = testUsers.create("lq" + i);
            Post post = createPost(me);
            Comment comment = createComment(post, actor, "댓글" + i);
            notificationService.apply(NotificationEvent.created(me, actor, Notification.Type.COMMENT, post, comment));
        }
    }

    private long countQueries(User me, int expected) throws Exception {
        entityManager.flush();
        entityManager.clear();
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        list(me).andExpect(jsonPath("$.notifications.length()").value(expected));

        return statistics.getPrepareStatementCount();
    }

    private ResultActions list(User user) throws Exception {
        return mockMvc.perform(get("/api/notifications").cookie(testUsers.cookie(user)))
                .andExpect(status().isOk());
    }

    private Post createPost(User writer) {
        Post p = new Post();
        p.setAuthor(writer);
        p.setContent("글");
        p.setImageUrl("/uploads/test.png");
        p.setCreatedAt(LocalDateTime.now());
        return postRepository.save(p);
    }

    private Comment createComment(Post post, User writer, String content) {
        Comment c = new Comment();
        c.setAuthor(writer);
        c.setPost(post);
        c.setContent(content);
        c.setCreatedAt(LocalDateTime.now());
        return commentRepository.save(c);
    }
}
