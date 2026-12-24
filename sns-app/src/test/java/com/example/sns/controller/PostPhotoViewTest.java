package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.PostRepository;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 화면마다 어느 사진 주소를 쓰는지와 GIF 표시 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PostPhotoViewTest {

    @Autowired MockMvc mockMvc;
    @Autowired TestUsers testUsers;
    @Autowired TestPosts testPosts;
    @Autowired PostRepository postRepository;

    @Test
    @DisplayName("피드와 모달은 큰 사진, 프로필은 썸네일을 쓴다")
    void 화면별_사진() throws Exception {
        User writer = testUsers.create("photoview");
        Post post = post(writer, "/uploads/post_1_a_1600");

        assertThat(page("/")).contains("src=\"http://img.test/uploads/post_1_a_1600\"").doesNotContain("gif-badge");
        assertThat(page("/posts/" + post.getId() + "/modal"))
                .contains("src=\"http://img.test/uploads/post_1_a_1600\"").doesNotContain("data-gif-src");
        assertThat(page("/profile/" + writer.getId())).contains("src=\"http://img.test/uploads/post_1_a_640\"");
        assertThat(page("/feed?author=" + writer.getId())).contains("src=\"http://img.test/uploads/post_1_a_640\"");
    }

    @Test
    @DisplayName("움직이는 GIF 글은 카드에 GIF 표시가 있고 모달에 GIF 주소가 있다")
    void 움직이는_GIF() throws Exception {
        User writer = testUsers.create("photoview");
        Post post = post(writer, "/uploads/post_1_a_gif_1600");

        assertThat(page("/")).contains("src=\"http://img.test/uploads/post_1_a_gif_1600\"", "class=\"gif-badge\"");
        assertThat(page("/profile/" + writer.getId())).contains("class=\"gif-badge\"");
        assertThat(page("/posts/" + post.getId() + "/modal"))
                .contains("data-gif-src=\"http://img.test/uploads/post_1_a_gif\"")
                .doesNotContain("gif-badge");
    }

    @Test
    @DisplayName("정지된 유저의 글은 모달에 GIF 주소를 내보내지 않는다")
    void 정지된_유저() throws Exception {
        User writer = testUsers.create("photoview");
        Post post = post(writer, "/uploads/post_1_a_gif_1600");
        writer.setSuspendedUntil(LocalDateTime.now().plusDays(1));

        assertThat(page("/posts/" + post.getId() + "/modal")).doesNotContain("/uploads/post_1_a");
    }

    @Test
    @DisplayName("썸네일 없이 올라간 옛 사진은 원래 주소를 그대로 쓴다")
    void 옛_사진() throws Exception {
        User writer = testUsers.create("photoview");
        post(writer, "/uploads/post_1_old.png");

        assertThat(page("/")).contains("src=\"http://img.test/uploads/post_1_old.png\"").doesNotContain("gif-badge");
        assertThat(page("/profile/" + writer.getId())).contains("src=\"http://img.test/uploads/post_1_old.png\"");
    }

    private Post post(User writer, String imageUrl) {
        Post post = testPosts.create(writer);
        post.setImageUrl(imageUrl);
        return postRepository.save(post);
    }

    private String page(String url) throws Exception {
        return mockMvc.perform(get(url)).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }
}
