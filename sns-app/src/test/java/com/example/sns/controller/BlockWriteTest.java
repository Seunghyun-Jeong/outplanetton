package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.notification.NotificationEvent;
import com.example.sns.entity.Comment;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.CommentRepository;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/** 차단 관계에서의 쓰기 요청. 차단당한 사실이 드러나지 않게 없는 대상과 같은 404로 답한다 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@RecordApplicationEvents
class BlockWriteTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    @Autowired
    private CommentRepository commentRepository;

    @Autowired
    private ApplicationEvents events;

    private User blocker;
    private User blocked;
    private User third;

    @BeforeEach
    void setUp() {
        blocker = testUsers.create("wblocker");
        blocked = testUsers.create("wblocked");
        third = testUsers.create("wthird");
    }

    @Test
    @DisplayName("어느 방향이든 차단 관계면 팔로우가 없는 회원과 같은 404이다")
    void 팔로우() throws Exception {
        block();

        rejected(blocked, put("/api/users/{id}/follow", blocker.getId()), "팔로우할 유저를 찾을 수 없습니다.");
        rejected(blocker, put("/api/users/{id}/follow", blocked.getId()), "팔로우할 유저를 찾을 수 없습니다.");
        rejected(blocked, delete("/api/users/{id}/follow", blocker.getId()), "팔로우할 유저를 찾을 수 없습니다.");
    }

    @Test
    @DisplayName("상대 글에 좋아요와 댓글을 달 수 없고, 좋아요 취소와 내 댓글 삭제는 된다")
    void 글() throws Exception {
        Post post = testPosts.create(blocker);
        Comment mine = comment(post, blocked, null);
        ok(blocked, put("/api/posts/{id}/like", post.getId()));
        block();

        rejected(blocked, put("/api/posts/{id}/like", post.getId()), "게시글을 찾을 수 없습니다.");
        rejected(blocked, write(post, "안녕", null), "게시글을 찾을 수 없습니다.");
        ok(blocked, delete("/api/posts/{id}/like", post.getId()));
        ok(blocked, delete("/api/posts/{postId}/comments/{id}", post.getId(), mine.getId()));
    }

    @Test
    @DisplayName("제3자의 글에서도 상대의 댓글에는 좋아요와 답글을 할 수 없다")
    void 제3자_글의_댓글() throws Exception {
        Post post = testPosts.create(third);
        Comment theirs = comment(post, blocker, null);
        Comment thirdRoot = comment(post, third, null);
        Comment theirReply = comment(post, blocker, thirdRoot);
        Comment underTheirs = comment(post, third, theirs);
        block();

        for (Comment target : new Comment[] {theirs, theirReply, underTheirs}) {
            rejected(blocked, put("/api/posts/{postId}/comments/{id}/like", post.getId(), target.getId()),
                    "댓글을 찾을 수 없습니다.");
            rejected(blocked, write(post, "답글", target.getId()), "답글을 달 댓글을 찾을 수 없습니다.");
        }
        ok(blocked, put("/api/posts/{postId}/comments/{id}/like", post.getId(), thirdRoot.getId()));
        ok(blocked, write(post, "답글", thirdRoot.getId()));
        ok(third, write(post, "답글", theirs.getId()));
    }

    @Test
    @DisplayName("멘션은 저장되지만 차단 관계인 상대에게는 알림 이벤트를 만들지 않는다")
    void 멘션() throws Exception {
        Post post = testPosts.create(third);
        block();

        ok(blocked, write(post, "@wblocker @wthird 안녕", null));
        ok(blocker, write(post, "@wblocked 안녕", null));

        assertThat(commentRepository.countByPostId(post.getId())).isEqualTo(2);
        assertThat(events.stream(NotificationEvent.class)
                .filter(e -> e.action() == NotificationEvent.Action.CREATE)
                .map(NotificationEvent::recipientId))
                .contains(third.getId())
                .doesNotContain(blocker.getId(), blocked.getId());
    }

    private void block() throws Exception {
        ok(blocker, put("/api/users/{id}/block", blocked.getId()));
    }

    private void ok(User user, MockHttpServletRequestBuilder request) throws Exception {
        mockMvc.perform(request.cookie(testUsers.cookie(user))).andExpect(status().isOk());
    }

    private void rejected(User user, MockHttpServletRequestBuilder request, String message) throws Exception {
        mockMvc.perform(request.cookie(testUsers.cookie(user)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value(message));
    }

    private MockHttpServletRequestBuilder write(Post post, String content, Long parentId) {
        return post("/api/posts/{id}/comments", post.getId()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"" + content + "\",\"parentId\":" + parentId + "}");
    }

    private Comment comment(Post post, User writer, Comment parent) {
        Comment c = new Comment();
        c.setAuthor(writer);
        c.setPost(post);
        c.setContent("댓글");
        c.setParent(parent);
        c.setCreatedAt(LocalDateTime.now());
        return commentRepository.save(c);
    }
}
