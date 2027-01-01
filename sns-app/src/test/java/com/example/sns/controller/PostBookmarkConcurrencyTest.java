package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.support.ConcurrentRequests;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.OutboxRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.PostService;
import com.example.sns.service.UserService;
import com.example.sns.support.TestWithdrawals;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 저장과 취소의 동시 요청, DB가 지우는 저장 기록, 커밋된 값으로 만든 커서를 확인한다.
 * 동시에 커밋돼야 하므로 트랜잭션으로 감싸지 않고, 만든 데이터는 끝나고 직접 지운다.
 * 잠금, 외래 키, 시각 정밀도가 H2와 MySQL에서 다를 수 있어 PostBookmarkConcurrencyMySqlTest가 MySQL에서 한 번 더 돌린다.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PostBookmarkConcurrencyTest {

    private static final int THREADS = 8;
    private static final int ROUNDS = 20;
    private static final int BURSTS = 5;

    @Autowired
    private TestWithdrawals testWithdrawals;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PostService postService;

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    private User author;
    private User saver;
    private Cookie cookie;

    @BeforeEach
    void setUp() {
        author = testUsers.create("bcauthor");
        saver = testUsers.create("bcsaver");
        cookie = testUsers.cookie(saver);
    }

    @AfterEach
    void tearDown() {
        for (User user : List.of(saver, author)) {
            userRepository.findById(user.getId()).ifPresent(testWithdrawals::withdrawAndPurge);
        }
        outboxRepository.deleteAllInBatch();
    }

    @Test
    @DisplayName("같은 글의 저장을 동시에 보내도 모두 성공하고 한 행만 남는다")
    void 저장_동시_요청() throws Exception {
        for (int i = 0; i < ROUNDS; i++) {
            Post post = testPosts.create(author);

            assertThat(concurrently(n -> put(url(post)))).isEqualTo(allOk(true));
            assertThat(rows(post)).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("저장 취소를 동시에 보내도 모두 성공하고 행이 남지 않는다")
    void 취소_동시_요청() throws Exception {
        for (int i = 0; i < ROUNDS; i++) {
            Post post = testPosts.create(author);
            mockMvc.perform(put(url(post)).cookie(cookie)).andExpect(status().isOk());

            assertThat(concurrently(n -> delete(url(post)))).isEqualTo(allOk(false));
            assertThat(rows(post)).isZero();
        }
    }

    @Test
    @DisplayName("저장과 취소가 섞여 동시에 와도 모두 성공하고 행은 많아야 하나다")
    void 저장과_취소_동시_요청() throws Exception {
        for (int i = 0; i < ROUNDS; i++) {
            Post post = testPosts.create(author);
            for (int burst = 0; burst < BURSTS; burst++) {
                Map<String, Long> responses = concurrently(n -> n % 2 == 0 ? put(url(post)) : delete(url(post)));

                assertThat(responses).isEqualTo(Map.of(
                        "200 {\"bookmarked\":true}", (long) THREADS / 2,
                        "200 {\"bookmarked\":false}", (long) THREADS / 2));
                assertThat(rows(post)).isBetween(0L, 1L);
            }
        }
    }

    @Test
    @DisplayName("저장 기록의 두 외래 키는 on delete cascade다")
    void 외래_키는_cascade() {
        List<String> rules = jdbcTemplate.queryForList(
                "SELECT rc.DELETE_RULE FROM INFORMATION_SCHEMA.REFERENTIAL_CONSTRAINTS rc "
                        + "JOIN INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc ON rc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME "
                        + "WHERE LOWER(tc.TABLE_NAME) = 'post_bookmark'", String.class);

        assertThat(rules).containsExactly("CASCADE", "CASCADE");
    }

    @Test
    @DisplayName("글을 삭제하면 그 글의 저장 기록이 지워진다")
    void 글_삭제() throws Exception {
        Post post = testPosts.create(author);
        mockMvc.perform(put(url(post)).cookie(cookie)).andExpect(status().isOk());

        postService.deletePost(post.getId(), author.getUsername(), "USER");

        assertThat(rows(post)).isZero();
    }

    @Test
    @DisplayName("저장한 사람이 탈퇴하면 저장 기록이 지워지고 글은 남는다")
    void 저장한_사람_탈퇴() throws Exception {
        Post post = testPosts.create(author);
        mockMvc.perform(put(url(post)).cookie(cookie)).andExpect(status().isOk());

        testWithdrawals.withdrawAndPurge(saver);

        assertThat(rows(post)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM post WHERE id = ?", Long.class, post.getId()))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("글쓴이가 탈퇴하면 그 글의 저장 기록이 지워진다")
    void 글쓴이_탈퇴() throws Exception {
        Post post = testPosts.create(author);
        mockMvc.perform(put(url(post)).cookie(cookie)).andExpect(status().isOk());

        testWithdrawals.withdrawAndPurge(author);

        assertThat(rows(post)).isZero();
    }

    @Test
    @DisplayName("저장 요청으로 쌓은 기록을 이어 받아도 저장한 순서의 역순이고 겹치거나 빠지지 않는다")
    void 저장한_시각으로_이어_받는다() throws Exception {
        List<Long> expected = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            Post post = testPosts.create(author);
            mockMvc.perform(put(url(post)).cookie(cookie)).andExpect(status().isOk());
            expected.add(0, post.getId());
        }

        List<Long> received = new ArrayList<>();
        String query = "";
        while (query != null) {
            String html = mockMvc.perform(get("/api/posts/bookmarks" + query).cookie(cookie))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            Pattern.compile("class=\"post-summary\"[^>]*data-post-id=\"(\\d+)\"").matcher(html).results()
                    .forEach(match -> received.add(Long.valueOf(match.group(1))));
            Matcher next = Pattern.compile("data-next=\"([^\"]+)\"").matcher(html);
            query = next.find() ? "?" + next.group(1).replace("&amp;", "&") : null;
        }

        assertThat(received).containsExactlyElementsOf(expected);
    }

    private long rows(Post post) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM post_bookmark WHERE post_id = ?",
                Long.class, post.getId());
    }

    private static String url(Post post) {
        return "/api/posts/" + post.getId() + "/bookmark";
    }

    private static Map<String, Long> allOk(boolean bookmarked) {
        return Map.of("200 {\"bookmarked\":" + bookmarked + "}", (long) THREADS);
    }

    private Map<String, Long> concurrently(Function<Integer, MockHttpServletRequestBuilder> request) throws Exception {
        return ConcurrentRequests.send(mockMvc, THREADS, n -> request.apply(n).cookie(cookie));
    }
}
