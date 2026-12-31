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
import java.util.Comparator;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/** 팔로잉 피드는 팔로우한 사람의 글과 내 글을 따로 읽어 합치므로, 합친 결과가 한 목록처럼 이어지는지 본다 */
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=WARN"
})
@Transactional
class FollowingFeedTest {

    @Autowired
    private PostService postService;

    @Autowired
    private FollowRepository followRepository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    private final LocalDateTime base = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).minusHours(1);

    private User me;
    private User friend;

    @BeforeEach
    void setUp() {
        me = testUsers.create("me");
        friend = testUsers.create("friend");
    }

    @Test
    @DisplayName("내 글과 팔로우한 사람의 글은 최신순으로 섞이고, 작성 시각이 같아도 페이지를 넘길 때 빠지거나 겹치지 않는다")
    void 섞인_글을_끝까지_넘긴다() {
        follow(me, friend);
        List<Post> written = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            // 4개씩 같은 시각이라 페이지 경계와 두 작성자에 걸친다
            written.add(testPosts.create(i % 3 == 0 ? me : friend, "p" + i, base.plusMinutes(i / 4)));
        }
        flushAndClear();

        assertThat(readAll()).containsExactlyElementsOf(newestFirst(written));
    }

    @Test
    @DisplayName("팔로우한 사람도 내 글도 없으면 비어 있고 새 글도 없다")
    void 글이_없다() {
        testPosts.create(friend, "팔로우하지 않은 사람의 글", base);
        flushAndClear();

        FeedPageDto page = firstPage();

        assertThat(page.getPosts()).isEmpty();
        assertThat(page.getNext()).isNull();
        assertThat(postService.hasNewPosts(following(), null, null)).isFalse();
    }

    @Test
    @DisplayName("팔로우 0명이면 내 글만 나오고, 내 새 글도 새 글로 센다")
    void 내_글만_있다() {
        Post older = testPosts.create(me, "먼저", base);
        Post newer = testPosts.create(me, "나중", base);
        flushAndClear();

        FeedPageDto page = firstPage();

        assertThat(ids(page)).containsExactly(newer.getId(), older.getId());
        assertThat(page.getNext()).isNull();
        assertThat(postService.hasNewPosts(following(), null, null)).isTrue();
        assertThat(postService.hasNewPosts(following(), older.getCreatedAt(), older.getId())).isTrue();
        assertThat(postService.hasNewPosts(following(), newer.getCreatedAt(), newer.getId())).isFalse();
    }

    @Test
    @DisplayName("글이 정확히 한 페이지면 다음 페이지가 없다")
    void 딱_한_페이지() {
        follow(me, friend);
        for (int i = 0; i < 10; i++) {
            testPosts.create(i % 2 == 0 ? me : friend, "p" + i, base.plusMinutes(i));
        }
        flushAndClear();

        FeedPageDto page = firstPage();

        assertThat(page.getPosts()).hasSize(10);
        assertThat(page.getNext()).isNull();
    }

    @Test
    @DisplayName("정지된 작성자의 글이 섞여 있어도 페이지가 덜 차지 않고 뒤의 글까지 읽힌다")
    void 정지된_작성자가_섞여_있다() {
        User banned = testUsers.create("banned");
        banned.setSuspendedUntil(LocalDateTime.now().plusDays(1));
        follow(me, friend);
        follow(me, banned);
        List<Post> visible = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            visible.add(testPosts.create(i % 2 == 0 ? me : friend, "p" + i, base.plusMinutes(i)));
        }
        // 첫 페이지 분량보다 많은 정지된 글이 맨 앞과 중간에 있다
        for (int i = 0; i < 15; i++) {
            testPosts.create(banned, "b" + i, base.plusMinutes(30 + i));
            testPosts.create(banned, "m" + i, base.plusMinutes(5));
        }
        flushAndClear();

        assertThat(firstPage().getPosts()).hasSize(10);
        assertThat(readAll()).containsExactlyElementsOf(newestFirst(visible));
        Post top = visible.get(visible.size() - 1);
        assertThat(postService.hasNewPosts(following(), top.getCreatedAt(), top.getId())).isFalse();
    }

    @Test
    @DisplayName("글과 팔로우가 늘어도 첫 페이지와 다음 페이지의 쿼리 수가 같다")
    void 쿼리_수() {
        List<Long> few = countQueries(12);
        List<Long> many = countQueries(30);

        assertThat(many).as("[첫 페이지, 다음 페이지] 12명일 때 %s, 30명일 때 %s", few, many).isEqualTo(few);
    }

    private List<Long> countQueries(int n) {
        User viewer = testUsers.create("v" + n);
        for (int i = 0; i < n; i++) {
            User followed = testUsers.create("a" + n + "_" + i);
            follow(viewer, followed);
            testPosts.create(followed);
            testPosts.create(viewer);
        }
        flushAndClear();
        FeedQuery query = FeedQuery.of("following", null, null, null, viewer.getId());
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();

        statistics.clear();
        FeedPageDto first = postService.getFeed(query, null, null);
        long firstQueries = statistics.getPrepareStatementCount();
        entityManager.clear();
        statistics.clear();
        nextPage(query, first);
        return List.of(firstQueries, statistics.getPrepareStatementCount());
    }

    /** 첫 페이지부터 서버가 준 커서를 따라 끝까지 읽은 글 id */
    private List<Long> readAll() {
        FeedPageDto page = firstPage();
        List<Long> received = new ArrayList<>(ids(page));
        while (page.getNext() != null) {
            page = nextPage(following(), page);
            received.addAll(ids(page));
        }
        return received;
    }

    private List<Long> newestFirst(List<Post> posts) {
        return posts.stream()
                .sorted(Comparator.comparing(Post::getCreatedAt).thenComparing(Post::getId).reversed())
                .map(Post::getId)
                .toList();
    }

    private FeedQuery following() {
        return FeedQuery.of("following", null, null, null, me.getId());
    }

    private FeedPageDto firstPage() {
        return postService.getFeed(following(), null, null);
    }

    private FeedPageDto nextPage(FeedQuery query, FeedPageDto page) {
        assertThat(page.getNext()).matches("beforeAt=[^&]+&beforeId=\\d+");
        String[] pairs = page.getNext().split("[=&]");
        return postService.getFeed(query, LocalDateTime.parse(pairs[1]), Long.parseLong(pairs[3]));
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
