package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.example.messages.support.ConcurrentRequests;
import com.example.sns.entity.Hashtag;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.HashtagRepository;
import com.example.sns.repository.OutboxRepository;
import com.example.sns.repository.PostHashtagRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.FileStorageService;
import com.example.sns.support.TestImages;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

/**
 * 아직 없는 해시태그를 여러 글이 동시에 써도 글이 모두 저장되고 태그는 한 행만 생기는지 확인한다.
 *
 * HTTP로 보내고 트랜잭션으로 감싸지 않는 이유는 LikeConcurrencyTest와 같다.
 * 데드락은 MySQL의 잠금에서 나므로 HashtagConcurrencyMySqlTest가 같은 테스트를 MySQL에서 한 번 더 돌린다.
 */
@SpringBootTest
@AutoConfigureMockMvc
class HashtagConcurrencyTest {

    private static final int THREADS = 8;
    /** 한 번으로는 겹치지 않고 지나갈 수 있어 새 태그로 반복한다 */
    private static final int ROUNDS = 20;
    private static final int TAGS = 10;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private HashtagRepository hashtagRepository;

    @Autowired
    private PostHashtagRepository postHashtagRepository;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    @MockitoBean
    private FileStorageService fileStorageService;

    private final List<User> authors = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(fileStorageService.storePostImage(any(), any())).thenReturn("/uploads/test.png");
        IntStream.range(0, THREADS).forEach(n -> authors.add(testUsers.create("hc_" + n)));
    }

    @AfterEach
    void tearDown() {
        authors.forEach(author -> {
            postRepository.deleteAll(postRepository.findByAuthorIdWithAuthor(author.getId()));
            userRepository.deleteById(author.getId());
        });
        hashtagRepository.deleteAll(hashtagRepository.findAll().stream()
                .filter(tag -> tag.getName().startsWith("hc_")).toList());
        outboxRepository.deleteAllInBatch();
    }

    @Test
    @DisplayName("같은 새 태그가 든 글을 동시에 올리면 글이 모두 저장되고 태그는 한 행이다")
    void 같은_새_태그로_동시에_글쓰기() throws Exception {
        assertAllSaved(1, 1, this::write);
    }

    @Test
    @DisplayName("새 태그 여러 개를 서로 다른 순서로 쓴 글을 동시에 올려도 모두 저장된다")
    void 순서가_다른_새_태그로_동시에_글쓰기() throws Exception {
        assertAllSaved(TAGS, TAGS, this::write);
    }

    @Test
    @DisplayName("새 태그가 글마다 일부만 겹치는 글을 동시에 올려도 모두 저장된다")
    void 일부만_겹치는_새_태그로_동시에_글쓰기() throws Exception {
        assertAllSaved(TAGS, TAGS / 2, this::write);
    }

    @Test
    @DisplayName("동시에 글을 고치면서 새 태그 여러 개를 서로 다른 순서로 넣어도 모두 저장된다")
    void 순서가_다른_새_태그로_동시에_글_수정() throws Exception {
        assertAllSaved(TAGS, TAGS, (n, content) -> {
            Post post = testPosts.create(authors.get(n), "고치기 전");
            return put("/api/posts/" + post.getId()).cookie(testUsers.cookie(authors.get(n)))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"content\":\"" + content + "\"}");
        });
    }

    private interface Request {
        RequestBuilder of(int n, String content);
    }

    /** 회차마다 새 태그 pool개를 두고, 글마다 그중 perPost개를 서로 다른 순서로 쓴다 */
    private void assertAllSaved(int pool, int perPost, Request request) throws Exception {
        Map<String, Long> responses = new TreeMap<>();
        Set<String> used = new HashSet<>();
        for (int round = 0; round < ROUNDS; round++) {
            List<List<String>> tags = new ArrayList<>();
            for (int n = 0; n < THREADS; n++) {
                tags.add(tagNames(round, n, pool, perPost));
                used.addAll(tags.get(n));
            }
            IntFunction<RequestBuilder> nth =
                    n -> request.of(n, tags.get(n).stream().map(name -> "#" + name).collect(Collectors.joining(" ")));
            // 예외 메시지에는 태그 이름이 섞여 같은 원인이 수십 줄로 갈라지므로 예외 종류까지만 남긴다
            ConcurrentRequests.send(mockMvc, THREADS, nth, response -> String.valueOf(response.getStatus()))
                    .forEach((response, count) -> responses.merge(response.split(":", 2)[0], count, Long::sum));
        }

        assertThat(responses).containsOnly(Map.entry("200", (long) THREADS * ROUNDS));
        assertThat(hashtagRepository.findAll()).extracting(Hashtag::getName)
                .filteredOn(name -> name.startsWith("hc_"))
                .containsExactlyInAnyOrderElementsOf(used);
        List<Long> postIds = authors.stream()
                .flatMap(author -> postRepository.findByAuthorIdWithAuthor(author.getId()).stream())
                .map(Post::getId).toList();
        assertThat(postIds).hasSize(THREADS * ROUNDS);
        assertThat(postHashtagRepository.findTagNamesByPostIds(postIds)).hasSize(THREADS * ROUNDS * perPost);
    }

    private List<String> tagNames(int round, int n, int pool, int perPost) {
        List<String> names = IntStream.range(0, pool)
                .mapToObj(tag -> "hc_" + round + "_" + tag)
                .collect(Collectors.toCollection(ArrayList::new));
        Collections.shuffle(names, new Random(n));
        return names.subList(0, perPost);
    }

    private RequestBuilder write(int n, String content) {
        return multipart("/api/posts")
                .file(new MockMultipartFile("image", "a.png", "image/png", TestImages.PNG))
                .param("content", content)
                .cookie(testUsers.cookie(authors.get(n)));
    }
}
