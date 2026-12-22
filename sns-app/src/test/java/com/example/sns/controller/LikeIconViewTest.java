package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sns.entity.Comment;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.support.TestUsers;
import java.time.LocalDateTime;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 좋아요 아이콘 테스트.
 *
 * 글 좋아요는 피드 카드와 상세 모달이 같은 동작이라 별 아이콘 조각(fragments/icons) 하나를 같이 쓴다.
 * 댓글 좋아요도 같은 별 조각을 쓰고, 하트는 어디에도 남지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class LikeIconViewTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private CommentRepository commentRepository;

    @Autowired
    private TestUsers testUsers;

    @Test
    @DisplayName("피드 카드의 글 좋아요는 별이고 하트가 없다")
    void 피드_카드는_별() throws Exception {
        savePost(testUsers.create("starwriter"));

        String main = mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(count(main, "ic-star")).isEqualTo(1);
        assertThat(count(main, "ic-heart")).isZero();
    }

    @Test
    @DisplayName("상세 모달의 글 좋아요와 댓글 좋아요는 모두 별이고 하트가 없다")
    void 모달은_글과_댓글_모두_별() throws Exception {
        User writer = testUsers.create("starmodal");
        Post post = savePost(writer);
        Comment comment = new Comment();
        comment.setPost(post);
        comment.setAuthor(writer);
        comment.setContent("댓글");
        comment.setCreatedAt(LocalDateTime.now());
        commentRepository.save(comment);

        String modal = mockMvc.perform(get("/posts/{id}/modal", post.getId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(count(modal, "ic-star")).isEqualTo(2);
        assertThat(count(modal, "ic-heart")).isZero();
    }

    private Post savePost(User writer) {
        Post post = new Post();
        post.setContent("게시글");
        post.setAuthor(writer);
        return postRepository.save(post);
    }

    private int count(String html, String token) {
        return html.split(Pattern.quote(token), -1).length - 1;
    }
}
