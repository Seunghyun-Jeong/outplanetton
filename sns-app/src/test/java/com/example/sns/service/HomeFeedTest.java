package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.sns.dto.FeedPageDto;
import com.example.sns.dto.FeedQuery;
import com.example.sns.dto.PostSummaryDto;
import com.example.sns.entity.Follow;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.FollowRepository;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.Transactional;

/** 로그인한 홈. 팔로잉 글과 추천 글을 섞은 목록을 저장해 두고 나눠 읽는다 */
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=WARN"
})
@Transactional
class HomeFeedTest {

    @Autowired
    private PostService postService;

    @Autowired
    private FollowRepository followRepository;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    private final LocalDateTime now = LocalDateTime.now();

    private User me;
    private User friend;
    private User stranger;

    @BeforeEach
    void setUp() {
        redis.delete("recommend:popular");
        me = testUsers.create("me");
        friend = testUsers.create("friend");
        stranger = testUsers.create("stranger");
        follow(me, friend);
    }

    @Test
    @DisplayName("내 글을 포함한 팔로잉 글 2개마다 추천 글 1개가 나온다")
    void 팔로잉_2개마다_추천_1개() {
        testPosts.create(friend, "f1", now.minusMinutes(1));
        testPosts.create(me, "f2", now.minusMinutes(2));
        testPosts.create(friend, "f3", now.minusMinutes(3));
        testPosts.create(friend, "f4", now.minusMinutes(4));
        testPosts.create(stranger, "r1", now.minusMinutes(5));
        testPosts.create(stranger, "r2", now.minusMinutes(6));
        testPosts.create(stranger, "r3", now.minusMinutes(7));
        flushAndClear();

        FeedPageDto page = firstPage(me);

        assertThat(page.getPosts()).extracting(PostSummaryDto::getContent)
                .containsExactly("f1", "f2", "r1", "f3", "f4", "r2", "r3");
        assertThat(page.getNext()).isNull();
    }

    @Test
    @DisplayName("내 글과 팔로우한 사람의 글은 최신순으로 섞이고, 작성 시각이 같으면 id가 큰 글이 먼저다")
    void 내_글과_팔로우한_글의_순서() {
        LocalDateTime base = now.truncatedTo(ChronoUnit.SECONDS).minusHours(1);
        testPosts.create(me, "내 옛 글", base);
        testPosts.create(friend, "친구 옛 글", base.plusMinutes(1));
        testPosts.create(friend, "같은 시각 친구 먼저", base.plusMinutes(2));
        testPosts.create(me, "같은 시각 나 나중", base.plusMinutes(2));
        testPosts.create(me, "같은 시각 나 먼저", base.plusMinutes(3));
        testPosts.create(friend, "같은 시각 친구 나중", base.plusMinutes(3));
        flushAndClear();

        assertThat(firstPage(me).getPosts()).extracting(PostSummaryDto::getContent).containsExactly(
                "같은 시각 친구 나중", "같은 시각 나 먼저", "같은 시각 나 나중", "같은 시각 친구 먼저",
                "친구 옛 글", "내 옛 글");
    }

    @Test
    @DisplayName("페이지 사이에 좋아요가 늘어도 겹치거나 빠지지 않는다")
    void 좋아요가_늘어도_겹치지_않는다() {
        List<Post> written = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            written.add(testPosts.create(friend, "f" + i, now.minusMinutes(i)));
            written.add(testPosts.create(stranger, "r" + i, now.minusMinutes(i)));
        }

        FeedPageDto page = firstPage(me);
        written.subList(written.size() - 6, written.size()).forEach(post -> testPosts.like(friend, post, now));
        redis.delete("recommend:popular");
        List<Long> received = new ArrayList<>(ids(page));
        while (page.getNext() != null) {
            page = nextPage(me, page);
            received.addAll(ids(page));
        }

        assertThat(received).containsExactlyInAnyOrderElementsOf(written.stream().map(Post::getId).toList());
    }

    @Test
    @DisplayName("팔로우한 사람이라도 정지됐으면 그 글은 나오지 않는다")
    void 정지된_작성자() {
        User suspended = testUsers.create("banned");
        follow(me, suspended);
        testPosts.create(suspended, "정지된 사람", now);
        testPosts.create(friend, "친구", now.minusMinutes(1));
        suspended.setSuspendedUntil(now.plusDays(1));
        flushAndClear();

        assertThat(firstPage(me).getPosts()).extracting(PostSummaryDto::getContent).containsExactly("친구");
    }

    @Test
    @DisplayName("글과 사용자가 늘어도 첫 페이지와 다음 페이지의 쿼리 수가 같다")
    void 쿼리_수() {
        List<Long> few = countQueries(8);
        List<Long> many = countQueries(30);

        assertThat(many).as("[첫 페이지, 다음 페이지] 8명일 때 %s, 30명일 때 %s", few, many).isEqualTo(few);
    }

    private List<Long> countQueries(int n) {
        User viewer = testUsers.create("v" + n);
        for (int i = 0; i < n; i++) {
            User followed = testUsers.create("a" + n + "_" + i);
            follow(viewer, followed);
            testPosts.like(viewer, testPosts.create(followed), now);
            testPosts.create(testUsers.create("b" + n + "_" + i));
        }
        flushAndClear();
        redis.delete("recommend:popular");
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();

        statistics.clear();
        FeedPageDto first = firstPage(viewer);
        long firstQueries = statistics.getPrepareStatementCount();
        entityManager.clear();
        statistics.clear();
        nextPage(viewer, first);
        return List.of(firstQueries, statistics.getPrepareStatementCount());
    }

    private FeedQuery homeOf(User user) {
        return FeedQuery.of("all", null, null, null, user.getId());
    }

    private FeedPageDto firstPage(User user) {
        return postService.getFeed(homeOf(user), null, null);
    }

    private FeedPageDto nextPage(User user, FeedPageDto page) {
        assertThat(page.getNext()).matches("list=[^&]+&position=\\d+");
        String[] pairs = page.getNext().split("[=&]");
        return postService.getFeed(homeOf(user), null, null, pairs[1], Integer.parseInt(pairs[3]));
    }

    private List<Long> ids(FeedPageDto page) {
        return page.getPosts().stream().map(PostSummaryDto::getId).toList();
    }

    private void follow(User follower, User following) {
        Follow follow = new Follow();
        follow.setFollower(follower);
        follow.setFollowing(following);
        followRepository.save(follow);
    }

    private void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }
}
