package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.example.sns.dto.CommentDto;
import com.example.sns.entity.Comment;
import com.example.sns.entity.Notification;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.event.NotificationEvent;
import com.example.sns.push.PushPublisher;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.support.RecordedNotifications;
import com.example.sns.support.TestUsers;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.annotation.Transactional;

/**
 * 글, 댓글, 사용자를 지우면 삭제 이벤트를 거쳐 관련 알림이 지워지는지 확인한다.
 * 알림 테이블은 다른 테이블을 참조하지 않으므로 cascade로는 지워지지 않는다.
 */
@SpringBootTest
@Transactional
@RecordApplicationEvents
class NotificationTargetDeletionTest {

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private PostService postService;

    @Autowired
    private CommentService commentService;

    @Autowired
    private UserService userService;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private CommentRepository commentRepository;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private ApplicationEvents events;

    @MockitoBean
    private PushPublisher pushPublisher;

    @Test
    @DisplayName("글을 지우면 그 글의 알림만 사라지고, 안 읽은 알림이 있던 받는 사람에게 배지 신호가 간다")
    void 글_삭제() {
        User author = testUsers.create("dauthor");
        User other = testUsers.create("dother");
        User liker = testUsers.create("dliker");
        Post post = createPost(author);
        Post otherPost = createPost(other);
        notificationService.apply(NotificationEvent.created(author, liker, Notification.Type.POST_LIKE, post));
        notificationService.apply(NotificationEvent.created(other, liker, Notification.Type.POST_LIKE, otherPost));
        reset();

        postService.deletePost(post.getId(), author.getUsername(), "USER");
        deliver();

        assertThat(rows()).containsExactly(row(other, liker, Notification.Type.POST_LIKE));
        verify(pushPublisher).notificationBadge(eq(author.getId()), isNull());
        verify(pushPublisher, never()).notificationBadge(eq(other.getId()), isNull());
    }

    @Test
    @DisplayName("답글이 달린 댓글을 지우면 댓글과 답글의 알림이 모두 사라진다")
    void 댓글_삭제() {
        User author = testUsers.create("dauthor");
        User writer = testUsers.create("dwriter");
        User replier = testUsers.create("dreplier");
        Post post = createPost(author);
        Long commentId = comment(post, writer, "원 댓글", null);
        comment(post, replier, "답글", commentId);
        comment(post, writer, "남는 댓글", null);
        deliver();
        assertThat(rows()).hasSize(4);
        reset();

        commentService.deleteComment(commentId, writer.getUsername(), "USER");
        deliver();

        assertThat(rows()).containsExactly(row(author, writer, Notification.Type.COMMENT));
        verify(pushPublisher).notificationBadge(eq(writer.getId()), isNull());
    }

    @Test
    @DisplayName("탈퇴하면 받은 알림, 보낸 알림, 그 사람의 글과 댓글의 답글에서 다른 사람끼리 생긴 알림이 모두 사라진다")
    void 탈퇴() {
        User leaver = testUsers.create("dleaver");
        User a = testUsers.create("dusera");
        User b = testUsers.create("duserb");
        User c = testUsers.create("duserc");
        Post leaverPost = createPost(leaver);
        Post otherPost = createPost(c);

        notificationService.apply(NotificationEvent.created(leaver, a, Notification.Type.FOLLOW, null));
        notificationService.apply(NotificationEvent.created(a, leaver, Notification.Type.FOLLOW, null));
        // 탈퇴자의 글에서 a가 b를 언급
        comment(leaverPost, a, "@duserb 안녕", null);
        // 탈퇴자의 댓글에 a가 답글을 달며 b를 언급 (알림의 받는 사람과 보낸 사람이 모두 탈퇴자가 아니다)
        Long leaverComment = comment(otherPost, leaver, "탈퇴자 댓글", null);
        comment(otherPost, a, "@duserb 답글", leaverComment);
        // 남아야 하는 알림
        notificationService.apply(NotificationEvent.created(b, a, Notification.Type.FOLLOW, null));
        notificationService.apply(NotificationEvent.created(c, b, Notification.Type.POST_LIKE, otherPost));
        deliver();
        reset();

        userService.deleteUser(leaver.getUsername());
        deliver();

        assertThat(rows()).containsExactlyInAnyOrder(
                row(b, a, Notification.Type.FOLLOW),
                row(c, b, Notification.Type.POST_LIKE));
        // b는 탈퇴자의 글과 답글 양쪽에 알림이 있어 삭제 이벤트마다 신호를 받는다
        verify(pushPublisher, atLeastOnce()).notificationBadge(eq(b.getId()), isNull());
        verify(pushPublisher, never()).notificationBadge(eq(leaver.getId()), isNull());
    }

    private Long comment(Post post, User writer, String content, Long parentId) {
        CommentDto dto = new CommentDto();
        dto.setContent(content);
        dto.setParentId(parentId);
        return commentService.addComment(post.getId(), dto, writer.getUsername());
    }

    private void deliver() {
        RecordedNotifications.apply(events, notificationService);
    }

    /** 영속성 컨텍스트에 남은 빈 컬렉션 때문에 cascade 대상이 빠지지 않게 비우고, 앞의 배지 신호는 잊는다 */
    private void reset() {
        entityManager.flush();
        entityManager.clear();
        clearInvocations(pushPublisher);
    }

    private List<String> rows() {
        entityManager.flush();
        return jdbcTemplate.query("SELECT recipient_id, actor_id, type FROM notification",
                (rs, n) -> rs.getLong(1) + ":" + rs.getLong(2) + ":" + rs.getString(3));
    }

    private String row(User recipient, User actor, Notification.Type type) {
        return recipient.getId() + ":" + actor.getId() + ":" + type;
    }

    private Post createPost(User writer) {
        Post p = new Post();
        p.setAuthor(writer);
        p.setContent("글");
        p.setImageUrl("/uploads/test.png");
        p.setCreatedAt(LocalDateTime.now());
        return postRepository.save(p);
    }
}
