package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.HashtagRepository;
import com.example.sns.repository.OutboxRepository;
import com.example.sns.repository.PostHashtagRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.FileStorageService;
import com.example.sns.service.HashtagService;
import com.example.sns.support.TestImages;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 태그 연결까지 저장한 뒤 데드락이 난 상황을 만들어, 글쓰기와 수정을 다시 실행한 결과를 확인한다.
 * open-in-view라 롤백한 영속성 컨텍스트를 다시 쓰므로 HTTP로 보낸다
 */
@SpringBootTest
@AutoConfigureMockMvc
class PostDeadlockRetryTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private HashtagRepository hashtagRepository;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    @Autowired
    private HashtagService hashtagService;

    @MockitoSpyBean
    private PostHashtagRepository postHashtagRepository;

    @MockitoBean
    private FileStorageService fileStorageService;

    private User author;

    @BeforeEach
    void setUp() {
        author = testUsers.create("retry_w");
        when(fileStorageService.storePostImage(any(), any())).thenReturn("/uploads/test.png");
    }

    @AfterEach
    void tearDown() {
        postRepository.deleteAll(postRepository.findByAuthorIdWithAuthor(author.getId()));
        userRepository.deleteById(author.getId());
        hashtagRepository.deleteAll(hashtagRepository.findByNameIn(List.of("retry_a", "retry_b", "retry_old")));
        outboxRepository.deleteAllInBatch();
    }

    @Test
    @DisplayName("글쓰기가 데드락으로 롤백되면 사진은 다시 올리지 않고 글을 다시 저장한다")
    void 글쓰기_재시도() throws Exception {
        deadlockOnceAfterSavingLinks();

        mockMvc.perform(multipart("/api/posts")
                        .file(new MockMultipartFile("image", "a.png", "image/png", TestImages.PNG))
                        .param("content", "#retry_a #retry_b")
                        .cookie(testUsers.cookie(author)))
                .andExpect(status().isOk());

        verify(fileStorageService, times(1)).storePostImage(any(), any());
        List<Post> posts = postRepository.findByAuthorIdWithAuthor(author.getId());
        assertThat(posts).hasSize(1);
        assertTags(posts.get(0));
    }

    @Test
    @DisplayName("글 수정이 데드락으로 롤백되면 글 조회부터 다시 해서 저장한다")
    void 글_수정_재시도() throws Exception {
        Post post = testPosts.create(author, "#retry_old 고치기 전");
        hashtagService.syncTags(post);
        deadlockOnceAfterSavingLinks();

        mockMvc.perform(put("/api/posts/" + post.getId()).cookie(testUsers.cookie(author))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"#retry_a #retry_b\"}"))
                .andExpect(status().isOk());

        Post saved = postRepository.findById(post.getId()).orElseThrow();
        assertThat(saved.getContent()).isEqualTo("#retry_a #retry_b");
        assertTags(saved);
    }

    private void deadlockOnceAfterSavingLinks() {
        // 리포지토리는 인터페이스라 doCallRealMethod를 못 쓴다. 두 번째부터는 스파이의 원래 동작으로 넘긴다
        Answer<?> original = mockingDetails(postHashtagRepository).getMockCreationSettings().getDefaultAnswer();
        doAnswer(invocation -> {
            original.answer(invocation);
            throw new CannotAcquireLockException("deadlock");
        })
                .doAnswer(original)
                .when(postHashtagRepository).saveAll(anyIterable());
    }

    private void assertTags(Post post) {
        assertThat(postHashtagRepository.findTagNamesByPostIds(List.of(post.getId())))
                .extracting(row -> row[1])
                .containsExactlyInAnyOrder("retry_a", "retry_b");
    }
}
