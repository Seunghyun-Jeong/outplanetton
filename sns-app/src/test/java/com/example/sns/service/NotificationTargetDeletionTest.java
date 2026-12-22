package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.DeletedTarget;
import com.example.messages.notification.NotificationEvent.DeletedTarget.Kind;
import com.example.sns.dto.CommentDto;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.PostRepository;
import com.example.sns.support.TestUsers;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.annotation.Transactional;

/**
 * 글, 댓글, 사용자를 지우면 지워지는 대상마다 삭제 이벤트가 나가는지 확인한다.
 * 알림은 다른 앱의 다른 스키마에 있어 cascade로는 지워지지 않는다. 이벤트를 받아 지우는 것은
 * notification-app의 NotificationTargetDeletionTest가 본다.
 */
@SpringBootTest
@Transactional
@RecordApplicationEvents
class NotificationTargetDeletionTest {

    @Autowired
    private PostService postService;

    @Autowired
    private CommentService commentService;

    @Autowired
    private UserService userService;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private ApplicationEvents events;

    @Test
    @DisplayName("글을 지우면 그 글의 삭제 이벤트가 나간다")
    void 글_삭제() {
        User author = testUsers.create("dauthor");
        Post post = createPost(author);
        reset();

        postService.deletePost(post.getId(), author.getUsername(), "USER");

        assertThat(deleted()).containsExactly(new DeletedTarget(Kind.POST, post.getId()));
    }

    @Test
    @DisplayName("답글이 달린 댓글을 지우면 댓글과 답글의 삭제 이벤트가 모두 나간다")
    void 댓글_삭제() {
        User author = testUsers.create("dauthor");
        User writer = testUsers.create("dwriter");
        User replier = testUsers.create("dreplier");
        Post post = createPost(author);
        Long commentId = comment(post, writer, "원 댓글", null);
        Long replyId = comment(post, replier, "답글", commentId);
        comment(post, writer, "남는 댓글", null);
        reset();

        commentService.deleteComment(commentId, writer.getUsername(), "USER");

        assertThat(deleted()).containsExactlyInAnyOrder(
                new DeletedTarget(Kind.COMMENT, commentId), new DeletedTarget(Kind.COMMENT, replyId));
    }

    @Test
    @DisplayName("탈퇴하면 회원, 그 사람의 글, 그 사람 댓글에 남이 단 답글의 삭제 이벤트가 나간다")
    void 탈퇴() {
        User leaver = testUsers.create("dleaver");
        User a = testUsers.create("dusera");
        User c = testUsers.create("duserc");
        Post leaverPost = createPost(leaver);
        Post otherPost = createPost(c);
        Long leaverComment = comment(otherPost, leaver, "탈퇴자 댓글", null);
        // 받는 사람과 보낸 사람이 모두 탈퇴자가 아닌 알림이 생길 수 있는 답글
        Long reply = comment(otherPost, a, "답글", leaverComment);
        reset();

        userService.deleteUser(leaver.getUsername());

        assertThat(deleted()).containsExactlyInAnyOrder(
                new DeletedTarget(Kind.USER, leaver.getId()),
                new DeletedTarget(Kind.POST, leaverPost.getId()),
                new DeletedTarget(Kind.COMMENT, reply));
    }

    private Long comment(Post post, User writer, String content, Long parentId) {
        CommentDto dto = new CommentDto();
        dto.setContent(content);
        dto.setParentId(parentId);
        return commentService.addComment(post.getId(), dto, writer.getUsername());
    }

    private List<DeletedTarget> deleted() {
        return events.stream(NotificationEvent.class)
                .filter(e -> e.action() == NotificationEvent.Action.TARGET_DELETED)
                .map(NotificationEvent::deletedTarget)
                .toList();
    }

    /** 영속성 컨텍스트에 남은 빈 컬렉션 때문에 cascade 대상이 빠지지 않게 비우고, 준비하며 나간 이벤트는 잊는다 */
    private void reset() {
        entityManager.flush();
        entityManager.clear();
        events.clear();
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
