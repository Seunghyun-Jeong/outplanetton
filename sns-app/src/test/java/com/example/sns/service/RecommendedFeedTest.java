package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.sns.dto.FeedPageDto;
import com.example.sns.dto.FeedQuery;
import com.example.sns.dto.PostSummaryDto;
import com.example.sns.entity.Follow;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.FollowRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * 로그인한 검색 탭에 나오는 추천의 후보와 페이징.
 *
 * 후보가 모자라면 최신 글로 채우기 때문에 "나온다"만으로는 통로를 확인할 수 없다.
 * 통로의 글은 오래된 글로, 방해용 글은 새 글로 만들어 통로의 글이 앞에 오는지 본다.
 */
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=WARN"
})
@Transactional
class RecommendedFeedTest {

    @Autowired
    private RecommendationService recommendationService;

    @Autowired
    private PostService postService;

    @Autowired
    private HashtagService hashtagService;

    @Autowired
    private FollowRepository followRepository;

    @Autowired
    private PostRepository postRepository;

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

    /** 인기글 기간(7일)보다 오래되고 함께 좋아요 기간(30일) 안인 시각 */
    private final LocalDateTime notPopular = now.minusDays(10);

    private User me;
    private User writer;

    @BeforeEach
    void setUp() {
        // 인기글 캐시는 테스트끼리 같은 Redis를 쓴다
        redis.delete("recommend:popular");
        me = testUsers.create("me");
        writer = testUsers.create("writer");
    }

    @Test
    @DisplayName("같은 글을 좋아요한 사람이 좋아요한 글이 최신 글보다 앞에 나온다")
    void 함께_좋아요() {
        User similar = testUsers.create("similar");
        Post shared = old("shared");
        Post theirs = old("theirs");
        Post noise = testPosts.create(writer, "noise", now);
        testPosts.like(me, shared, notPopular);
        testPosts.like(similar, shared, notPopular);
        testPosts.like(similar, theirs, notPopular);

        List<Long> recommended = recommend(me);

        assertBefore(recommended, theirs, noise);
        assertThat(recommended).doesNotContain(shared.getId());
    }

    @Test
    @DisplayName("좋아요가 없는 글도 내가 좋아요한 글과 태그가 같으면 최신 글보다 앞에 나온다")
    void 해시태그() {
        Post liked = tagged(writer, "#cat liked");
        Post sameTag = tagged(writer, "#cat unseen");
        Post noise = testPosts.create(writer, "noise", now);
        testPosts.like(me, liked, notPopular);

        assertBefore(recommend(me), sameTag, noise);
    }

    @Test
    @DisplayName("좋아요 기록이 없는 사람에게는 인기글이 최신 글보다 앞에 나온다")
    void 인기글() {
        Post popular = old("popular");
        Post noise = testPosts.create(writer, "noise", now);
        testPosts.like(testUsers.create("fan"), popular, now);

        assertBefore(recommend(me), popular, noise);
    }

    @Test
    @DisplayName("어느 통로에서도 내 글, 좋아요한 글, 팔로우한 사람과 정지된 사람의 글은 나오지 않는다")
    void 제외_조건() {
        User similar = testUsers.create("similar");
        User followed = testUsers.create("followed");
        User suspended = testUsers.create("suspended");
        suspended.setSuspendedUntil(now.plusDays(1));
        follow(me, followed);
        Post liked = tagged(writer, "#cat liked");
        Post mine = tagged(me, "#cat mine");
        Post byFollowed = tagged(followed, "#cat followed");
        Post bySuspended = tagged(suspended, "#cat suspended");
        testPosts.like(me, liked, now);
        // 함께 좋아요와 인기글의 후보가 되게 비슷한 사람이 모두 좋아요한다
        for (Post post : List.of(liked, mine, byFollowed, bySuspended)) {
            testPosts.like(similar, post, now);
        }

        assertThat(recommend(me))
                .doesNotContain(liked.getId(), mine.getId(), byFollowed.getId(), bySuspended.getId());
    }

    @Test
    @DisplayName("같은 사람이 같은 글에 좋아요 두 행을 가져도 한 명으로 센다")
    void 좋아요는_사람_수로_센다() {
        User first = testUsers.create("first");
        User second = testUsers.create("second");
        Post twoPeople = old("two people");
        Post twoRows = old("two rows");
        testPosts.like(first, twoPeople, now);
        testPosts.like(second, twoPeople, now);
        testPosts.like(first, twoRows, now);
        testPosts.like(first, twoRows, now);

        assertBefore(recommend(me), twoPeople, twoRows);
    }

    @Test
    @DisplayName("후보가 모자라면 최신 글로 채운다")
    void 최신_글로_채운다() {
        Post older = testPosts.create(writer, "older", now);
        Post newer = testPosts.create(writer, "newer", now.plusSeconds(1));

        assertBefore(recommend(me), newer, older);
    }

    @Test
    @DisplayName("페이지 사이에 좋아요가 늘어도 겹치거나 빠지지 않는다")
    void 좋아요가_늘어도_겹치지_않는다() {
        List<Post> written = write(25);

        FeedPageDto page = firstPage(me);
        // 뒤쪽(오래된) 글에만 좋아요를 더해 다시 계산하면 순서가 달라지게 한다
        written.subList(0, 3).forEach(post -> testPosts.like(writer, post, now));
        redis.delete("recommend:popular");
        assertThat(ids(firstPage(me))).isNotEqualTo(ids(page));
        List<Long> received = new ArrayList<>(ids(page));
        while (page.getNext() != null) {
            page = nextPage(me, page);
            received.addAll(ids(page));
        }

        assertThat(received).doesNotHaveDuplicates()
                .containsAll(written.stream().map(Post::getId).toList());
    }

    @Test
    @DisplayName("목록을 만든 뒤 삭제된 글은 빠지고 페이지는 채우지 않는다")
    void 삭제된_글은_빠진다() {
        write(30);
        FeedPageDto first = firstPage(me);
        Long deleted = Long.valueOf(redis.opsForValue()
                .get("recommend:feed:" + me.getId() + ":" + cursor(first).get("list")).split(",")[14]);
        postRepository.deleteById(deleted);
        flushAndClear();

        FeedPageDto second = nextPage(me, first);

        assertThat(second.getPosts()).hasSize(11);
        assertThat(ids(second)).doesNotContain(deleted);
        assertThat(cursor(second)).containsEntry("position", "24");
    }

    @Test
    @DisplayName("남의 목록 id로는 그 목록을 볼 수 없고 내 새 목록의 첫 페이지를 받는다")
    void 남의_목록은_볼_수_없다() {
        write(25);
        User other = testUsers.create("other");
        Post mine = testPosts.create(other, "other wrote", now.plusHours(1));
        String myList = cursor(firstPage(me)).get("list");

        FeedPageDto page = postService.getFeed(recommendOf(other), null, null, myList, 12);

        assertThat(ids(page)).doesNotContain(mine.getId()).hasSize(12);
        assertThat(cursor(page)).containsEntry("position", "12").doesNotContainEntry("list", myList);
    }

    @Test
    @DisplayName("만료된 목록이면 새 목록의 첫 페이지를 준다")
    void 만료된_목록() {
        write(25);
        String expired = UUID.randomUUID().toString();

        FeedPageDto page = postService.getFeed(recommendOf(me), null, null, expired, 20);

        assertThat(ids(page)).isEqualTo(ids(firstPage(me)));
        assertThat(cursor(page)).containsEntry("position", "12").doesNotContainEntry("list", expired);
    }

    @Test
    @DisplayName("끝 페이지와 끝을 넘은 위치에는 다음이 없다")
    void 끝_페이지() {
        write(14);
        FeedPageDto first = firstPage(me);
        String listId = cursor(first).get("list");

        FeedPageDto beyond = postService.getFeed(recommendOf(me), null, null, listId, 100_000);
        FeedPageDto last = nextPage(me, first);
        while (last.getNext() != null) {
            last = nextPage(me, last);
        }

        assertThat(last.getPosts()).isNotEmpty();
        assertThat(beyond.getPosts()).isEmpty();
        assertThat(beyond.getNext()).isNull();
    }

    @Test
    @DisplayName("비슷한 사람과 후보 글이 늘어도 첫 페이지와 다음 페이지의 쿼리 수가 같다")
    void 쿼리_수() {
        List<Long> few = countQueries(2);
        List<Long> many = countQueries(20);

        assertThat(many).as("[첫 페이지, 다음 페이지] 2명일 때 %s, 20명일 때 %s", few, many).isEqualTo(few);
    }

    private List<Long> countQueries(int n) {
        User viewer = testUsers.create("v" + n);
        Post liked = tagged(writer, "#tag" + n + " liked");
        testPosts.like(viewer, liked, now);
        for (int i = 0; i < n; i++) {
            User similar = testUsers.create("s" + n + "_" + i);
            testPosts.like(similar, liked, now);
            testPosts.like(similar, tagged(similar, "#tag" + n + " " + i), now);
        }
        write(15);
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

    private Post old(String content) {
        return testPosts.create(writer, content, notPopular);
    }

    private Post tagged(User author, String content) {
        Post post = testPosts.create(author, content, now.minusDays(2));
        hashtagService.syncTags(post);
        return post;
    }

    private List<Post> write(int count) {
        List<Post> posts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            posts.add(testPosts.create(writer, "post " + i, now.minusMinutes(count - i)));
        }
        return posts;
    }

    private List<Long> recommend(User user) {
        flushAndClear();
        return recommendationService.searchPage(user.getId(), null, 0, 1000).postIds();
    }

    private void assertBefore(List<Long> ids, Post first, Post second) {
        assertThat(ids).contains(first.getId(), second.getId());
        assertThat(ids.indexOf(first.getId())).isLessThan(ids.indexOf(second.getId()));
    }

    private FeedQuery recommendOf(User user) {
        return FeedQuery.of("search", null, null, null, user.getId());
    }

    private FeedPageDto firstPage(User user) {
        return postService.getFeed(recommendOf(user), null, null);
    }

    private FeedPageDto nextPage(User user, FeedPageDto page) {
        Map<String, String> cursor = cursor(page);
        return postService.getFeed(recommendOf(user), null, null,
                cursor.get("list"), Integer.parseInt(cursor.get("position")));
    }

    private Map<String, String> cursor(FeedPageDto page) {
        assertThat(page.getNext()).isNotNull();
        Map<String, String> values = new HashMap<>();
        for (String pair : page.getNext().split("&")) {
            String[] keyValue = pair.split("=", 2);
            values.put(keyValue[0], keyValue[1]);
        }
        return values;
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
