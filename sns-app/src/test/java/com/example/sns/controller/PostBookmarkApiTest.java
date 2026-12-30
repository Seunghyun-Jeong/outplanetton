package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.notification.NotificationEvent;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.service.UserBlockService;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.servlet.http.Cookie;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 글 저장(북마크). 저장 목록은 본인만 보고, 저장한 시각의 역순이며, 차단과 정지는 목록에서만 숨긴다.
 */
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=WARN"
})
@AutoConfigureMockMvc
@RecordApplicationEvents
@Transactional
class PostBookmarkApiTest {

    private static final String LIST = "/api/posts/bookmarks";
    private static final Pattern CARD_ID = Pattern.compile("class=\"post-summary\"[^>]*data-post-id=\"(\\d+)\"");
    private static final Pattern NEXT = Pattern.compile("data-next=\"([^\"]+)\"");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private UserBlockService userBlockService;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private ApplicationEvents applicationEvents;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    private User writer;
    private User me;
    private Cookie cookie;

    @BeforeEach
    void setUp() {
        writer = testUsers.create("bmwriter");
        me = testUsers.create("bmme");
        cookie = testUsers.cookie(me);
    }

    @Test
    @DisplayName("저장과 취소는 같은 요청을 두 번 보내도 결과가 같고, 다시 저장해도 저장한 시각은 처음 그대로다")
    void 저장과_취소는_멱등이다() throws Exception {
        Post post = testPosts.create(writer);
        LocalDateTime first = LocalDateTime.of(2026, 1, 1, 0, 0);

        save(post);
        jdbcTemplate.update("UPDATE post_bookmark SET saved_at = ? WHERE post_id = ?", first, post.getId());
        save(post);

        assertThat(savedAt(post)).containsExactly(first);

        unsave(post);
        unsave(post);
        assertThat(savedAt(post)).isEmpty();

        save(post);
        assertThat(savedAt(post)).singleElement().satisfies(at -> assertThat(at).isAfter(first));
        assertThat(applicationEvents.stream(NotificationEvent.class)).isEmpty();
    }

    @Test
    @DisplayName("저장 목록은 저장한 순서의 역순이고, 저장한 시각이 같은 행이 페이지 경계에 걸려도 겹치거나 빠지지 않는다")
    void 저장한_순서의_역순으로_이어_받는다() throws Exception {
        LocalDateTime base = LocalDateTime.now().minusDays(1);
        List<Post> posts = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            posts.add(testPosts.create(writer, "글 " + i, base.plusMinutes(i)));
        }
        // 글을 쓴 순서와 반대로 저장한다. 10번째부터 19번째는 저장한 시각이 같아 12장 경계에 걸린다
        List<Long> expected = new ArrayList<>();
        for (int saved = 0; saved < 30; saved++) {
            Post post = posts.get(29 - saved);
            bookmark(post, base.plusHours(1).plusSeconds(saved >= 10 && saved < 20 ? 10 : saved));
            expected.add(0, post.getId());
        }

        List<Long> received = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        String html = list(LIST);
        while (true) {
            received.addAll(cardIds(html));
            sizes.add(cardIds(html).size());
            Matcher next = NEXT.matcher(html);
            if (!next.find()) {
                break;
            }
            assertThat(next.group(1)).contains("beforeSavedAt=", "beforeBookmarkId=");
            html = list(LIST + "?" + next.group(1).replace("&amp;", "&"));
        }

        assertThat(received).containsExactlyElementsOf(expected);
        assertThat(sizes).containsExactly(12, 12, 6);
    }

    @Test
    @DisplayName("저장 목록에는 내가 저장한 글만 나온다")
    void 다른_사람의_저장_목록은_볼_수_없다() throws Exception {
        Post mine = testPosts.create(writer);
        Post theirs = testPosts.create(writer);
        User other = testUsers.create("bmother");
        save(mine);
        mockMvc.perform(put(url(theirs)).cookie(testUsers.cookie(other))).andExpect(status().isOk());

        assertThat(cardIds(list(LIST))).containsExactly(mine.getId());
        // 회원 id를 덧붙여도 받지 않는다
        assertThat(cardIds(list(LIST + "?userId=" + other.getId()))).containsExactly(mine.getId());
    }

    @Test
    @DisplayName("비로그인은 저장 목록, 저장, 취소 모두 401이다")
    void 비로그인은_401() throws Exception {
        Post post = testPosts.create(writer);

        mockMvc.perform(get(LIST)).andExpect(status().isUnauthorized());
        mockMvc.perform(put(url(post))).andExpect(status().isUnauthorized());
        mockMvc.perform(delete(url(post))).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("게시물, 저장됨 탭은 본인 프로필에만 있다")
    void 탭은_본인_프로필에만() throws Exception {
        String own = page("/profile/" + me.getId(), cookie);
        String others = page("/profile/" + writer.getId(), cookie);
        String anonymous = mockMvc.perform(get("/profile/{id}", me.getId()))
                .andReturn().getResponse().getContentAsString();

        assertThat(own).contains("data-tab=\"saved\"", "저장됨</button>");
        assertThat(others).doesNotContain("data-tab=\"saved\"", "저장됨</button>");
        assertThat(anonymous).doesNotContain("data-tab=\"saved\"", "저장됨</button>");
    }

    @Test
    @DisplayName("차단 관계인 사람의 글은 저장이 404이고 목록에서 빠지며, 취소는 되고, 해제하면 다시 나온다")
    void 차단_관계() throws Exception {
        User blockedByMe = testUsers.create("bmblocked");
        User blocksMe = testUsers.create("bmblocker");
        Post mineTarget = testPosts.create(blockedByMe);
        Post theirTarget = testPosts.create(blocksMe);
        Post cancelled = testPosts.create(blockedByMe);
        Post notSaved = testPosts.create(blocksMe);
        save(mineTarget);
        save(theirTarget);
        save(cancelled);

        userBlockService.block(me.getId(), blockedByMe.getId());
        userBlockService.block(blocksMe.getId(), me.getId());

        assertThat(cardIds(list(LIST))).isEmpty();
        mockMvc.perform(put(url(notSaved)).cookie(cookie)).andExpect(status().isNotFound());
        mockMvc.perform(put(url(mineTarget)).cookie(cookie)).andExpect(status().isNotFound());
        unsave(cancelled);
        assertThat(savedAt(mineTarget)).hasSize(1);

        userBlockService.unblock(me.getId(), blockedByMe.getId());
        userBlockService.unblock(blocksMe.getId(), me.getId());

        assertThat(cardIds(list(LIST))).containsExactly(theirTarget.getId(), mineTarget.getId());
    }

    @Test
    @DisplayName("정지된 사람의 글은 목록에서 빠지고 정지가 풀리면 다시 나온다")
    void 정지() throws Exception {
        Post post = testPosts.create(writer);
        save(post);

        writer.setSuspendedUntil(LocalDateTime.now().plusDays(1));
        entityManager.flush();
        assertThat(cardIds(list(LIST))).isEmpty();
        assertThat(savedAt(post)).hasSize(1);

        writer.setSuspendedUntil(null);
        entityManager.flush();
        assertThat(cardIds(list(LIST))).containsExactly(post.getId());
    }

    @Test
    @DisplayName("없는 글의 저장과 취소는 404다")
    void 없는_글() throws Exception {
        mockMvc.perform(put("/api/posts/999999/bookmark").cookie(cookie)).andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/posts/999999/bookmark").cookie(cookie)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("빈 목록 안내는 첫 페이지에만 나온다")
    void 빈_목록_안내() throws Exception {
        assertThat(list(LIST)).contains("저장한 게시글이 없습니다.");
        assertThat(list(LIST + "?beforeSavedAt=2026-01-01T00:00&beforeBookmarkId=1"))
                .doesNotContain("저장한 게시글이 없습니다.");
    }

    @Test
    @DisplayName("피드 카드와 상세 모달의 저장 버튼은 내 저장 여부를 보여 준다")
    void 카드와_모달의_저장_상태() throws Exception {
        Post post = testPosts.create(writer);
        String modal = "/posts/" + post.getId() + "/modal";

        assertThat(List.of(page("/feed", cookie), page(modal, cookie))).allSatisfy(html -> assertThat(html)
                .contains("aria-label=\"저장\"", "aria-pressed=\"false\""));

        save(post);

        assertThat(List.of(page("/feed", cookie), page(modal, cookie), list(LIST))).allSatisfy(html -> assertThat(html)
                .contains("aria-label=\"저장 취소\"", "aria-pressed=\"true\""));
    }

    @Test
    @DisplayName("글이 늘어도 저장 목록의 쿼리 수가 같다")
    void 글_수와_관계없이_쿼리_수가_같다() throws Exception {
        saveByNewAuthors(0, 2);
        long few = countListQueries();
        saveByNewAuthors(2, 12);
        long many = countListQueries();

        assertThat(many).as("글 2개일 때 %d회, 12개일 때 %d회", few, many).isEqualTo(few);
    }

    /** 작성자를 글마다 달리해, 작성자를 따로 읽으면 쿼리 수가 늘게 한다 */
    private void saveByNewAuthors(int from, int to) {
        for (int i = from; i < to; i++) {
            bookmark(testPosts.create(testUsers.create("bmw" + i)), LocalDateTime.now());
        }
    }

    private long countListQueries() throws Exception {
        entityManager.flush();
        entityManager.clear();
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        list(LIST);
        return statistics.getPrepareStatementCount();
    }

    private void bookmark(Post post, LocalDateTime savedAt) {
        jdbcTemplate.update("INSERT INTO post_bookmark (user_id, post_id, saved_at) VALUES (?, ?, ?)",
                me.getId(), post.getId(), savedAt);
    }

    private List<LocalDateTime> savedAt(Post post) {
        return jdbcTemplate.queryForList("SELECT saved_at FROM post_bookmark WHERE user_id = ? AND post_id = ?",
                LocalDateTime.class, me.getId(), post.getId());
    }

    private static String url(Post post) {
        return "/api/posts/" + post.getId() + "/bookmark";
    }

    private void save(Post post) throws Exception {
        mockMvc.perform(put(url(post)).cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"bookmarked\":true}"));
    }

    private void unsave(Post post) throws Exception {
        mockMvc.perform(delete(url(post)).cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"bookmarked\":false}"));
    }

    private String list(String url) throws Exception {
        return page(url, cookie);
    }

    private String page(String url, Cookie as) throws Exception {
        return mockMvc.perform(get(url).cookie(as))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private static List<Long> cardIds(String html) {
        return CARD_ID.matcher(html).results().map(match -> Long.valueOf(match.group(1))).toList();
    }
}
