package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.json.EventJson;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationTopic;
import com.example.sns.entity.Comment;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.CommentLikeRepository;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.OutboxRepository;
import com.example.sns.repository.PostLikeRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.PostService;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 같은 사람의 좋아요, 취소 요청이 동시에 와도 행과 알림 이벤트가 어긋나지 않는지 확인한다.
 *
 * HTTP로 보내는 이유: open-in-view라 요청 전체가 한 Hibernate 세션을 쓰므로 서비스만 부르면 실제 동작과 다르다.
 * 동시에 커밋돼야 하므로 트랜잭션으로 감싸지 않고, 만든 데이터는 끝나고 직접 지운다.
 * H2와 MySQL은 잠금 동작이 달라 LikeConcurrencyMySqlTest가 같은 테스트를 MySQL에서 한 번 더 돌린다.
 */
@SpringBootTest
@AutoConfigureMockMvc
class LikeConcurrencyTest {

    private static final int THREADS = 8;
    /** 한 번으로는 겹치지 않고 지나갈 수 있어 새 글, 댓글로 반복한다 */
    private static final int ROUNDS = 20;
    /** 좋아요와 취소를 섞을 때는 같은 글에 이어서 보내, 행이 있을 때와 없을 때가 모두 나오게 한다 */
    private static final int BURSTS = 5;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PostService postService;

    @Autowired
    private PostLikeRepository postLikeRepository;

    @Autowired
    private CommentRepository commentRepository;

    @Autowired
    private CommentLikeRepository commentLikeRepository;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private EventJson eventJson;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    private final ExecutorService executor = Executors.newFixedThreadPool(THREADS);
    private final List<Post> posts = new ArrayList<>();
    private User author;
    private User liker;
    private Cookie cookie;

    @BeforeEach
    void setUp() {
        author = testUsers.create("lcauthor");
        liker = testUsers.create("lcliker");
        cookie = testUsers.cookie(liker);
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
        posts.forEach(post -> postService.deletePost(post.getId(), author.getUsername(), "USER"));
        userRepository.delete(liker);
        userRepository.delete(author);
        outboxRepository.deleteAllInBatch();
    }

    @Test
    @DisplayName("글에 좋아요를 동시에 눌러도 모두 성공하고 한 행과 알림 이벤트 한 건만 남는다")
    void 글_좋아요_동시_요청() throws Exception {
        List<Round> rounds = new ArrayList<>();
        for (int i = 0; i < ROUNDS; i++) {
            Post post = newPost();
            Map<String, Long> responses = concurrently(n -> put(postUrl(post)));
            rounds.add(new Round(responses, postLikeRepository.countByPost(post), events(post).size()));
        }

        assertThat(rounds).containsOnly(new Round(allOk(true), 1, 1));
    }

    @Test
    @DisplayName("댓글에 좋아요를 동시에 눌러도 모두 성공하고 한 행만 남는다")
    void 댓글_좋아요_동시_요청() throws Exception {
        List<Round> rounds = new ArrayList<>();
        for (int i = 0; i < ROUNDS; i++) {
            Comment comment = newComment();
            Map<String, Long> responses = concurrently(n -> put(commentUrl(comment)));
            rounds.add(new Round(responses, commentLikeRepository.countByComment(comment), 0));
        }

        assertThat(rounds).containsOnly(new Round(allOk(true), 1, 0));
    }

    @Test
    @DisplayName("글 좋아요 취소를 동시에 보내도 모두 성공하고 취소 이벤트는 한 건이다")
    void 글_취소_동시_요청() throws Exception {
        List<Round> rounds = new ArrayList<>();
        for (int i = 0; i < ROUNDS; i++) {
            Post post = newPost();
            mockMvc.perform(put(postUrl(post)).cookie(cookie)).andExpect(status().isOk());
            Map<String, Long> responses = concurrently(n -> delete(postUrl(post)));
            assertThat(events(post)).extracting(NotificationEvent::action)
                    .containsExactly(NotificationEvent.Action.CREATE, NotificationEvent.Action.CANCEL);
            rounds.add(new Round(responses, postLikeRepository.countByPost(post), events(post).size()));
        }

        assertThat(rounds).containsOnly(new Round(allOk(false), 0, 2));
    }

    @Test
    @DisplayName("댓글 좋아요 취소를 동시에 보내도 모두 성공하고 행이 남지 않는다")
    void 댓글_취소_동시_요청() throws Exception {
        List<Round> rounds = new ArrayList<>();
        for (int i = 0; i < ROUNDS; i++) {
            Comment comment = newComment();
            mockMvc.perform(put(commentUrl(comment)).cookie(cookie)).andExpect(status().isOk());
            Map<String, Long> responses = concurrently(n -> delete(commentUrl(comment)));
            rounds.add(new Round(responses, commentLikeRepository.countByComment(comment), 0));
        }

        assertThat(rounds).containsOnly(new Round(allOk(false), 0, 0));
    }

    @Test
    @DisplayName("글의 좋아요와 취소가 섞여 동시에 와도 모두 성공하고 알림 이벤트가 남은 행과 맞는다")
    void 글_좋아요와_취소_동시_요청() throws Exception {
        for (int i = 0; i < ROUNDS; i++) {
            Post post = newPost();
            // 있는 행을 지우는 경우도 나오게 절반은 좋아요한 상태에서 시작한다
            if (i % 2 == 0) {
                mockMvc.perform(put(postUrl(post)).cookie(cookie)).andExpect(status().isOk());
            }
            for (int burst = 0; burst < BURSTS; burst++) {
                Map<String, Long> responses = concurrently(n -> n % 2 == 0 ? put(postUrl(post)) : delete(postUrl(post)));

                assertThat(responses).isEqualTo(Map.of(
                        "200 {\"liked\":true}", (long) THREADS / 2, "200 {\"liked\":false}", (long) THREADS / 2));
                long rows = postLikeRepository.countByPost(post);
                List<NotificationEvent> events = events(post);
                assertThat(rows).isBetween(0L, 1L);
                // 생성과 취소가 번갈아 저장돼야 하고, 마지막 것이 지금 행 상태와 같아야 한다
                for (int e = 0; e < events.size(); e++) {
                    assertThat(events.get(e).action()).as("이벤트 %s", events)
                            .isEqualTo(e % 2 == 0 ? NotificationEvent.Action.CREATE : NotificationEvent.Action.CANCEL);
                }
                assertThat(events.size() % 2).isEqualTo((int) rows);
            }
        }
    }

    @Test
    @DisplayName("댓글의 좋아요와 취소가 섞여 동시에 와도 모두 성공하고 행은 많아야 하나다")
    void 댓글_좋아요와_취소_동시_요청() throws Exception {
        for (int i = 0; i < ROUNDS; i++) {
            Comment comment = newComment();
            for (int burst = 0; burst < BURSTS; burst++) {
                Map<String, Long> responses = concurrently(
                        n -> n % 2 == 0 ? put(commentUrl(comment)) : delete(commentUrl(comment)));

                assertThat(responses).isEqualTo(Map.of(
                        "200 {\"liked\":true}", (long) THREADS / 2, "200 {\"liked\":false}", (long) THREADS / 2));
                assertThat(commentLikeRepository.countByComment(comment)).isBetween(0L, 1L);
            }
        }
    }

    private Post newPost() {
        Post post = testPosts.create(author);
        posts.add(post);
        return post;
    }

    private Comment newComment() {
        Comment comment = new Comment();
        comment.setAuthor(author);
        comment.setPost(newPost());
        comment.setContent("댓글");
        return commentRepository.save(comment);
    }

    private static String postUrl(Post post) {
        return "/api/posts/" + post.getId() + "/like";
    }

    private static String commentUrl(Comment comment) {
        return "/api/posts/" + comment.getPost().getId() + "/comments/" + comment.getId() + "/like";
    }

    private static Map<String, Long> allOk(boolean liked) {
        return Map.of("200 {\"liked\":" + liked + "}", (long) THREADS);
    }

    /** 요청 THREADS개를 한꺼번에 출발시켜, 응답(상태 코드와 본문)별 개수를 돌려준다 */
    private Map<String, Long> concurrently(Function<Integer, MockHttpServletRequestBuilder> request) throws Exception {
        CyclicBarrier start = new CyclicBarrier(THREADS);
        List<Future<String>> futures = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            MockHttpServletRequestBuilder builder = request.apply(i).cookie(cookie);
            futures.add(executor.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                try {
                    var response = mockMvc.perform(builder).andReturn().getResponse();
                    return response.getStatus() + " " + response.getContentAsString();
                } catch (Exception e) {
                    // 처리하지 않은 예외는 실제 서버라면 500이다. 원인을 실패 메시지에 남긴다
                    return "예외 " + e.getCause();
                }
            }));
        }
        List<String> responses = new ArrayList<>();
        for (Future<String> future : futures) {
            responses.add(future.get(30, TimeUnit.SECONDS));
        }
        return responses.stream().collect(Collectors.groupingBy(Function.identity(), TreeMap::new, Collectors.counting()));
    }

    /** 이 글의 좋아요 알림 이벤트, 저장된 순서대로 */
    private List<NotificationEvent> events(Post post) {
        return outboxRepository.findAll().stream()
                .sorted(Comparator.comparing(row -> row.getId()))
                .filter(row -> NotificationTopic.NAME.equals(row.getTopic()))
                .map(row -> eventJson.read(row.getPayload(), NotificationEvent.class))
                .filter(event -> post.getId().equals(event.postId()))
                .toList();
    }

    private record Round(Map<String, Long> responses, long rows, int events) {
    }
}
