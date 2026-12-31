package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.notification.NotificationItem;
import com.example.messages.notification.NotificationType;
import com.example.sns.client.NotificationClient;
import com.example.sns.entity.Comment;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.exception.NotificationUnavailableException;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * 알림 앱은 id만 주므로 목록을 열 때 회원, 글, 댓글의 지금 값을 붙여 주는지, 안 읽은 수와 읽음 처리를 알림 앱에
 * 넘기는지, 알림 앱에 닿지 못하면 503인지 확인한다. 알림 앱 클라이언트는 mock으로 바꾼다.
 */
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=WARN"
})
@AutoConfigureMockMvc
@Transactional
class NotificationListApiTest {

    private long nextId;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private NotificationClient notificationClient;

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

    @Autowired
    private TestPosts testPosts;

    @Test
    @DisplayName("프로필 사진과 댓글 내용은 지금 값이 보인다")
    void 지금_값을_보여_준다() throws Exception {
        User me = testUsers.create("lme");
        User actor = testUsers.create("lactor");
        Post post = testPosts.create(me);
        Comment comment = createComment(post, actor, "처음 내용");
        given(me, item(NotificationType.COMMENT, actor, post, comment));
        entityManager.flush();
        entityManager.clear();

        userRepository.findById(actor.getId()).orElseThrow().setProfileImageUrl("/uploads/new.png");
        commentRepository.findById(comment.getId()).orElseThrow().setContent("고친 내용");

        list(me)
                .andExpect(jsonPath("$.notifications[0].type").value("COMMENT"))
                .andExpect(jsonPath("$.notifications[0].actorUsername").value("lactor"))
                .andExpect(jsonPath("$.notifications[0].actorId").value(actor.getId()))
                .andExpect(jsonPath("$.notifications[0].actorProfileImageUrl").value("http://img.test/uploads/new.png"))
                .andExpect(jsonPath("$.notifications[0].postId").value(post.getId()))
                .andExpect(jsonPath("$.notifications[0].postImageUrl").value("http://img.test/uploads/test.png"))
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
        Post post = testPosts.create(me);
        Post deletedPost = testPosts.create(me);
        Comment deletedComment = createComment(post, actor, "지울 댓글");
        given(me,
                item(NotificationType.FOLLOW, actor, null, null),
                item(NotificationType.POST_LIKE, actor, deletedPost, null),
                item(NotificationType.COMMENT, actor, post, deletedComment),
                item(NotificationType.FOLLOW, gone, null, null),
                item(NotificationType.FOLLOW, suspended, null, null));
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
    @DisplayName("탈퇴 유예 중인 사람의 댓글에 남이 단 답글의 알림은 빠진다")
    void 유예_중인_원_댓글의_답글_알림은_빠진다() throws Exception {
        User me = testUsers.create("lme");
        User actor = testUsers.create("lactor");
        User leaver = testUsers.create("lleaver");
        Post post = testPosts.create(me);
        Comment hiddenReply = createReply(createComment(post, leaver, "유예 원댓글"), actor, "가려질 답글");
        Comment shownReply = createReply(createComment(post, me, "남는 원댓글"), actor, "남는 답글");
        given(me,
                item(NotificationType.COMMENT, actor, post, hiddenReply),
                item(NotificationType.MENTION, actor, post, hiddenReply),
                item(NotificationType.COMMENT, actor, post, shownReply));
        leaver.requestWithdrawal(LocalDateTime.now());
        entityManager.flush();
        entityManager.clear();

        list(me)
                .andExpect(jsonPath("$.notifications.length()").value(1))
                .andExpect(jsonPath("$.notifications[0].commentContent").value("남는 답글"));
    }

    @Test
    @DisplayName("알림이 2개일 때와 10개일 때 목록의 쿼리 수가 같다")
    void 쿼리_수가_늘지_않는다() throws Exception {
        User me = testUsers.create("lme");
        List<NotificationItem> notifications = new ArrayList<>();
        addCommentNotifications(me, notifications, 0, 2);
        given(me, notifications.toArray(NotificationItem[]::new));
        long few = countQueries(me, 2);

        addCommentNotifications(me, notifications, 2, 10);
        given(me, notifications.toArray(NotificationItem[]::new));
        long many = countQueries(me, 10);

        assertThat(many).isEqualTo(few);
    }

    @Test
    @DisplayName("안 읽은 수는 알림 앱의 값을 주고, 로그인하지 않으면 알림 앱을 부르지 않고 0을 준다")
    void 안_읽은_수() throws Exception {
        User me = testUsers.create("lme");
        when(notificationClient.unreadCount(me.getId())).thenReturn(7L);

        mockMvc.perform(get("/api/notifications/unread-count").cookie(testUsers.cookie(me)))
                .andExpect(jsonPath("$.count").value(7));
        mockMvc.perform(get("/api/notifications/unread-count"))
                .andExpect(jsonPath("$.count").value(0));

        verify(notificationClient, times(1)).unreadCount(any());
    }

    @Test
    @DisplayName("읽음 처리는 로그인한 사람의 id로 알림 앱에 넘긴다")
    void 읽음_처리() throws Exception {
        User me = testUsers.create("lme");

        mockMvc.perform(post("/api/notifications/read").cookie(testUsers.cookie(me)))
                .andExpect(status().isOk());

        verify(notificationClient).markAllAsRead(me.getId());
    }

    @Test
    @DisplayName("알림 앱을 부르지 못하면 목록, 안 읽은 수, 읽음 처리가 모두 503과 안내 문구를 준다")
    void 알림_앱에_닿지_못하면_503() throws Exception {
        User me = testUsers.create("lme");
        NotificationUnavailableException failure = new NotificationUnavailableException(new IOException("연결 실패"));
        when(notificationClient.recent(me.getId())).thenThrow(failure);
        when(notificationClient.unreadCount(me.getId())).thenThrow(failure);
        doThrow(failure).when(notificationClient).markAllAsRead(me.getId());

        for (var request : List.of(get("/api/notifications"), get("/api/notifications/unread-count"),
                post("/api/notifications/read"))) {
            mockMvc.perform(request.cookie(testUsers.cookie(me)))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.message").value(failure.getMessage()));
        }
    }

    /** 알림 앱이 me의 알림으로 이 목록을 준다 */
    private void given(User me, NotificationItem... notifications) {
        when(notificationClient.recent(me.getId())).thenReturn(List.of(notifications));
    }

    private NotificationItem item(NotificationType type, User actor, Post post, Comment comment) {
        return new NotificationItem(++nextId, type, actor.getId(), post != null ? post.getId() : null,
                comment != null ? comment.getId() : null, LocalDateTime.now(), false);
    }

    /** 보낸 사람, 글, 댓글, 원 댓글 작성자가 모두 다른 알림이어야 건마다 조회하는 코드가 드러난다 */
    private void addCommentNotifications(User me, List<NotificationItem> notifications, int from, int to) {
        for (int i = from; i < to; i++) {
            User actor = testUsers.create("lq" + i);
            Post post = testPosts.create(me);
            Comment root = createComment(post, testUsers.create("lp" + i), "원댓글" + i);
            Comment comment = createReply(root, actor, "댓글" + i);
            notifications.add(item(NotificationType.COMMENT, actor, post, comment));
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

    private Comment createReply(Comment parent, User writer, String content) {
        Comment reply = createComment(parent.getPost(), writer, content);
        reply.setParent(parent);
        return reply;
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
