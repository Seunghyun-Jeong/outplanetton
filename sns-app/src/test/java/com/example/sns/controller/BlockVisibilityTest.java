package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.notification.NotificationItem;
import com.example.messages.notification.NotificationType;
import com.example.sns.client.NotificationClient;
import com.example.sns.entity.Comment;
import com.example.sns.entity.Follow;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.FollowRepository;
import com.example.sns.service.HashtagService;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 차단 관계면 서로의 것이 어느 조회에서도 안 보이고, 제3자와 비로그인에게는 그대로 보이는지.
 * blocker가 blocked를 차단하고, 양쪽이 각각 보는 화면을 확인한다.
 */
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=WARN"
})
@AutoConfigureMockMvc
@Transactional
class BlockVisibilityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private NotificationClient notificationClient;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    @Autowired
    private CommentRepository commentRepository;

    @Autowired
    private FollowRepository followRepository;

    @Autowired
    private HashtagService hashtagService;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private final LocalDateTime base = LocalDateTime.now().minusHours(1);

    private User blocker;
    private User blocked;
    private User third;
    private Post blockerPost;
    private Post blockedPost;
    private Post thirdPost;

    @BeforeEach
    void setUp() {
        redis.delete("recommend:popular");
        blocker = testUsers.create("vblocker");
        blocked = testUsers.create("vblocked");
        third = testUsers.create("vthird");
        thirdPost = post(third, "#sky third-글", 0);
        blockerPost = post(blocker, "#sky blocker-글", 1);
        blockedPost = post(blocked, "#sky blocked-글", 2);
    }

    @Test
    @DisplayName("홈, 검색 탭, 해시태그, 해시태그 검색, 프로필 작성자 피드에서 서로의 글이 안 보인다")
    void 피드() throws Exception {
        block(blocker, blocked);

        for (String url : List.of("/feed", "/feed?tab=search", "/feed?tag=sky", "/feed?tab=search&q=sky", "/")) {
            assertThat(page(url, blocker)).as(url).contains("third-글").doesNotContain("blocked-글");
            assertThat(page(url, blocked)).as(url).contains("third-글").doesNotContain("blocker-글");
            assertThat(page(url, third)).as(url).contains("blocker-글", "blocked-글");
            assertThat(page(url, null)).as(url).contains("blocker-글", "blocked-글");
        }
        assertThat(page("/feed?author=" + blocked.getId(), blocker)).doesNotContain("blocked-글");
        assertThat(page("/feed?author=" + blocker.getId(), blocked)).doesNotContain("blocker-글");
        assertThat(page("/feed?author=" + blocked.getId(), third)).contains("blocked-글");
    }

    @Test
    @DisplayName("해시태그 피드의 다음 페이지에서도 서로의 글이 안 보이고 페이지는 정해진 수만큼 채운다")
    void 다음_페이지() throws Exception {
        for (int i = 0; i < 12; i++) {
            post(third, "#sky more-" + i, 10 + i * 2);
            post(blocked, "#sky hidden-" + i, 11 + i * 2);
        }
        block(blocker, blocked);

        String first = page("/feed?tag=sky", blocker);
        Matcher next = Pattern.compile("data-next=\"([^\"]+)\"").matcher(first);
        assertThat(next.find()).isTrue();
        String second = page("/feed?tag=sky&" + next.group(1).replace("&amp;", "&"), blocker);

        assertThat(cards(first)).isEqualTo(10);
        assertThat(cards(second)).isEqualTo(4);
        assertThat(first + second).doesNotContain("hidden-", "blocked-글");
    }

    @Test
    @DisplayName("새 글 확인은 차단 관계의 새 글을 새 글로 치지 않는다")
    void 새_글_확인() throws Exception {
        String url = "/api/feed/new?tag=sky&afterAt=" + blockerPost.getCreatedAt() + "&afterId=" + blockerPost.getId();
        block(blocker, blocked);

        assertThat(page(url, blocker)).contains("false");
        assertThat(page(url, third)).contains("true");
        assertThat(page(url, null)).contains("true");
    }

    @Test
    @DisplayName("저장해 둔 추천 목록을 읽을 때도 차단이 바로 반영된다")
    void 저장한_추천_목록() throws Exception {
        String first = page("/feed?tab=search", blocker);
        assertThat(first).contains("blocked-글");
        String list = redis.keys("recommend:feed:" + blocker.getId() + ":*").iterator().next();
        String listId = list.substring(list.lastIndexOf(':') + 1);

        block(blocked, blocker);

        assertThat(page("/feed?tab=search&list=" + listId + "&position=0", blocker))
                .contains("third-글").doesNotContain("blocked-글");
    }

    @Test
    @DisplayName("차단 관계의 글은 상세, 댓글, 답글, 댓글 하나 조회가 모두 404이다")
    void 상세() throws Exception {
        Comment root = comment(blockedPost, third, "원 댓글", null);
        comment(blockedPost, third, "답글", root);
        block(blocker, blocked);
        String base = "/posts/" + blockedPost.getId();

        for (String url : List.of(base + "/modal", base + "/comments",
                base + "/comments/" + root.getId() + "/replies", base + "/comments/" + root.getId())) {
            mockMvc.perform(get(url).cookie(testUsers.cookie(blocker))).andExpect(status().isNotFound());
            mockMvc.perform(get(url).cookie(testUsers.cookie(third))).andExpect(status().isOk());
            mockMvc.perform(get(url)).andExpect(status().isOk());
        }
        mockMvc.perform(get("/posts/{id}/modal", blockerPost.getId()).cookie(testUsers.cookie(blocked)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/posts/{id}/modal", 999999L)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("서로의 댓글과 답글은 안 보이고, 안 보이는 원 댓글의 답글도 안 보이며, 답글 수는 보이는 것만 센다")
    void 댓글() throws Exception {
        Comment blockedRoot = comment(thirdPost, blocked, "blocked-원댓글", null);
        Comment under = comment(thirdPost, third, "그-아래-답글", blockedRoot);
        Comment thirdRoot = comment(thirdPost, third, "third-원댓글", null);
        Comment blockedReply = comment(thirdPost, blocked, "blocked-답글", thirdRoot);
        comment(thirdPost, third, "third-답글", thirdRoot);
        block(blocker, blocked);
        String base = "/posts/" + thirdPost.getId();

        String roots = page(base + "/comments", blocker);
        assertThat(roots).contains("third-원댓글", "data-reply-count=\"1\"").doesNotContain("blocked-원댓글");
        assertThat(page(base + "/modal", blocker))
                .doesNotContain("blocked-원댓글")
                .contains("<span class=\"comment-count\">5</span>");
        assertThat(page(base + "/comments/" + thirdRoot.getId() + "/replies", blocker))
                .contains("third-답글").doesNotContain("blocked-답글");
        assertThat(page(base + "/comments/" + blockedRoot.getId() + "/replies", blocker))
                .doesNotContain("그-아래-답글");
        for (Comment hidden : List.of(blockedRoot, under, blockedReply)) {
            mockMvc.perform(get(base + "/comments/" + hidden.getId()).cookie(testUsers.cookie(blocker)))
                    .andExpect(status().isNotFound());
        }

        assertThat(page(base + "/comments", third))
                .contains("blocked-원댓글", "data-reply-count=\"2\"");
        assertThat(page(base + "/comments/" + blockedRoot.getId() + "/replies", null)).contains("그-아래-답글");
    }

    @Test
    @DisplayName("내가 차단당한 쪽이어도 차단한 사람의 댓글이 안 보인다")
    void 댓글_반대_방향() throws Exception {
        comment(thirdPost, blocker, "blocker-원댓글", null);
        block(blocker, blocked);

        assertThat(page("/posts/" + thirdPost.getId() + "/comments", blocked)).doesNotContain("blocker-원댓글");
    }

    @Test
    @DisplayName("멘션 링크는 차단 관계인 상대에게는 주지 않고 글자로 남긴다")
    void 멘션_링크() throws Exception {
        comment(thirdPost, third, "@vblocked 안녕", null);
        block(blocker, blocked);
        String url = "/posts/" + thirdPost.getId() + "/comments";

        assertThat(page(url, blocker)).contains("@vblocked 안녕").doesNotContain("&quot;userId&quot;");
        assertThat(page(url, third)).contains("&quot;userId&quot;:" + blocked.getId());
    }

    @Test
    @DisplayName("아이디 검색, 팔로워와 팔로잉 목록에서 서로를 뺀다")
    void 검색과_팔로우_목록() throws Exception {
        follow(blocker, third);
        follow(blocked, third);
        follow(third, blocker);
        follow(third, blocked);
        block(blocker, blocked);

        assertThat(usernames("/api/search?q=vblock", blocker)).containsExactly("vblocker");
        assertThat(usernames("/api/search?q=vblock", blocked)).containsExactly("vblocked");
        assertThat(usernames("/api/search?q=vblock", third)).containsExactly("vblocked", "vblocker");
        assertThat(usernames("/api/search?q=vblock", null)).containsExactly("vblocked", "vblocker");

        for (String type : List.of("followers", "following")) {
            String url = "/api/users/" + third.getId() + "/" + type;
            assertThat(usernames(url, blocker)).containsExactly("vblocker");
            assertThat(usernames(url, blocked)).containsExactly("vblocked");
            assertThat(usernames(url, null)).containsExactly("vblocked", "vblocker");
        }
    }

    @Test
    @DisplayName("나를 차단한 사람의 팔로우 정보와 목록은 0과 빈 목록이다")
    void 차단한_사람의_팔로우_정보() throws Exception {
        follow(third, blocker);
        follow(blocker, third);
        block(blocker, blocked);
        String base = "/api/users/" + blocker.getId();

        String info = page(base + "/follow", blocked);
        assertThat(JsonPath.<Integer>read(info, "$.followerCount")).isZero();
        assertThat(JsonPath.<Integer>read(info, "$.followingCount")).isZero();
        assertThat(JsonPath.<Boolean>read(info, "$.following")).isFalse();
        for (String path : List.of("/followers", "/following")) {
            assertThat(usernames(base + path, blocked)).isEmpty();
            assertThat(JsonPath.<Boolean>read(page(base + path, blocked), "$.hasNext")).isFalse();
            assertThat(usernames(base + path, third)).containsExactly("vthird");
        }
        assertThat(JsonPath.<Integer>read(page(base + "/follow", third), "$.followerCount")).isEqualTo(1);
        mockMvc.perform(get("/api/users/{id}/followers", 999999L).cookie(testUsers.cookie(blocked)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("알림 목록은 차단 관계인 사람의 알림과 그 사람 글의 알림을 가린다")
    void 알림_목록() throws Exception {
        when(notificationClient.recent(blocker.getId())).thenReturn(List.of(
                item(1, NotificationType.FOLLOW, blocked, null),
                item(2, NotificationType.MENTION, third, blockedPost),
                item(3, NotificationType.FOLLOW, third, null)));
        when(notificationClient.recent(blocked.getId())).thenReturn(List.of(
                item(4, NotificationType.FOLLOW, blocker, null),
                item(5, NotificationType.FOLLOW, third, null)));
        block(blocker, blocked);

        assertThat(JsonPath.<List<Integer>>read(page("/api/notifications", blocker), "$.notifications[*].id"))
                .containsExactly(3);
        assertThat(JsonPath.<List<Integer>>read(page("/api/notifications", blocked), "$.notifications[*].id"))
                .containsExactly(5);
    }

    @Test
    @DisplayName("댓글, 답글, 알림이 늘어도 쿼리 수가 같다")
    void 쿼리_수() throws Exception {
        Comment root = comment(thirdPost, third, "원 댓글", null);
        block(blocker, blocked);
        List<NotificationItem> notifications = new ArrayList<>();
        when(notificationClient.recent(blocker.getId())).thenReturn(notifications);
        List<String> urls = List.of("/posts/" + thirdPost.getId() + "/comments",
                "/posts/" + thirdPost.getId() + "/comments/" + root.getId() + "/replies",
                "/api/notifications");

        addActivity(root, notifications, 0, 2);
        List<Long> few = queryCounts(urls);
        addActivity(root, notifications, 2, 10);

        assertThat(queryCounts(urls)).isEqualTo(few);
    }

    /** 작성자, 멘션 대상이 모두 달라야 건마다 조회하는 코드가 드러난다 */
    private void addActivity(Comment root, List<NotificationItem> notifications, int from, int to) {
        for (int i = from; i < to; i++) {
            User writer = testUsers.create("vq" + i);
            User mentioned = testUsers.create("vqm" + i);
            comment(thirdPost, writer, "@" + mentioned.getUsername() + " 원", null);
            comment(thirdPost, writer, "@" + mentioned.getUsername() + " 답", root);
            notifications.add(item(i, NotificationType.MENTION, writer, post(mentioned, "글", 100 + i)));
        }
    }

    private List<Long> queryCounts(List<String> urls) throws Exception {
        List<Long> counts = new ArrayList<>();
        for (String url : urls) {
            entityManager.flush();
            entityManager.clear();
            Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
            statistics.clear();
            page(url, blocker);
            counts.add(statistics.getPrepareStatementCount());
        }
        return counts;
    }

    private NotificationItem item(long id, NotificationType type, User actor, Post post) {
        return new NotificationItem(id, type, actor.getId(), post != null ? post.getId() : null, null,
                LocalDateTime.now(), false);
    }

    private Post post(User author, String content, int minutes) {
        Post post = testPosts.create(author, content, base.plusMinutes(minutes));
        hashtagService.syncTags(post);
        return post;
    }

    private Comment comment(Post post, User writer, String content, Comment parent) {
        Comment c = new Comment();
        c.setAuthor(writer);
        c.setPost(post);
        c.setContent(content);
        c.setParent(parent);
        c.setCreatedAt(LocalDateTime.now());
        return commentRepository.save(c);
    }

    private void follow(User follower, User following) {
        Follow follow = new Follow();
        follow.setFollower(follower);
        follow.setFollowing(following);
        followRepository.save(follow);
    }

    private void block(User from, User to) throws Exception {
        entityManager.flush();
        mockMvc.perform(put("/api/users/{id}/block", to.getId()).cookie(testUsers.cookie(from)))
                .andExpect(status().isOk());
    }

    /** viewer가 null이면 비로그인 */
    private String page(String url, User viewer) throws Exception {
        var request = get(url);
        if (viewer != null) {
            request.cookie(testUsers.cookie(viewer));
        }
        return mockMvc.perform(request).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private List<String> usernames(String url, User viewer) throws Exception {
        List<String> names = JsonPath.read(page(url, viewer), "$.users[*].username");
        return names.stream().sorted().toList();
    }

    private static long cards(String html) {
        return Pattern.compile("<div[^>]*class=\"post-summary\"[^>]*>").matcher(html).results().count();
    }
}
