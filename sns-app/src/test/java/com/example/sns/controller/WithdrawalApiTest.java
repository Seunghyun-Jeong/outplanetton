package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.example.messages.auth.AuthCookies;
import com.example.messages.json.EventJson;
import com.example.messages.member.MemberEvent;
import com.example.messages.member.MemberTopic;
import com.example.messages.notification.NotificationItem;
import com.example.messages.notification.NotificationType;
import com.example.sns.client.NotificationClient;
import com.example.sns.config.AuthTokenIssuer;
import com.example.sns.entity.LoginHistory;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.push.PushSocketHandler;
import com.example.sns.repository.LoginHistoryRepository;
import com.example.sns.repository.OutboxRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.RefreshTokenService;
import com.example.sns.service.UserBlockService;
import com.example.sns.service.UserService;
import com.example.sns.service.WithdrawalPurgeService;
import com.example.sns.support.FakeSocketSession;
import com.example.sns.support.LoginAttemptKeys;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import com.example.sns.support.TestWithdrawals;
import com.example.sns.util.DateTimeDisplay;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.io.UnsupportedEncodingException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 탈퇴 요청, 유예 중의 로그인과 노출, 취소, 삭제 작업. 회원과 글을 남기므로 DB를 따로 쓰고 끝나면 버린다 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:withdrawal;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@DirtiesContext
class WithdrawalApiTest {

    private static final String PASSWORD = "Test1234!";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    @Autowired
    private TestWithdrawals testWithdrawals;

    @Autowired
    private UserService userService;

    @Autowired
    private WithdrawalPurgeService withdrawalPurgeService;

    @MockitoSpyBean
    private UserRepository userRepository;

    @MockitoSpyBean
    private UserBlockService userBlockService;

    @MockitoBean
    private NotificationClient notificationClient;

    @Autowired
    private RefreshTokenService refreshTokenService;

    @Autowired
    private LoginHistoryRepository loginHistoryRepository;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private EventJson eventJson;

    @Autowired
    private PushSocketHandler socketHandler;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    void 비우기() {
        jdbc.update("delete from comment_like");
        jdbc.update("delete from comment where parent_id is not null");
        for (String table : List.of("comment", "post_like", "post_bookmark", "post_hashtag", "hashtag", "follow",
                "user_block", "report", "refresh_token", "post", "user", "login_history", "notification_outbox")) {
            jdbc.update("delete from " + table);
        }
        LoginAttemptKeys.clear(redis);
    }

    @Test
    @DisplayName("탈퇴를 요청하면 지우지 않고 모든 기기의 토큰을 무효로 하고 소켓을 닫는다")
    void 탈퇴_요청() throws Exception {
        User leaver = testUsers.create("leaver");
        testPosts.create(leaver);
        Cookie here = testUsers.cookie(leaver);
        Cookie otherRefresh = new Cookie(AuthTokenIssuer.REFRESH_COOKIE, refreshTokenService.issue(leaver));
        FakeSocketSession socket = FakeSocketSession.connect(socketHandler, leaver.getId());
        // 확인창 문구의 일수는 서버의 유예 기간에서 나온다
        assertThat(body(get("/"), here))
                .contains("data-grace-days=\"" + User.WITHDRAWAL_GRACE_PERIOD.toDays() + "\"");

        MockHttpServletResponse response = perform(delete("/api/users/me"), here);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getCookie(AuthCookies.ACCESS).getMaxAge()).isZero();
        assertThat(userRepository.findById(leaver.getId()).orElseThrow().isWithdrawalPending()).isTrue();
        assertThat(count("post")).isEqualTo(1);
        for (Cookie old : List.of(here, otherRefresh)) {
            assertThat(perform(post("/api/auth/refresh"), old).getStatus()).as(old.getName()).isEqualTo(401);
        }
        await().until(socket::closed);
        assertThat(memberEvents()).extracting(MemberEvent::withdrawalPending).containsExactly(true);
    }

    @Test
    @DisplayName("이미 유예 중이면 다시 요청해도 삭제 날짜가 밀리지 않는다")
    void 중복_요청() {
        User leaver = testUsers.create("leaver");
        userService.requestWithdrawal(leaver.getId());
        LocalDateTime first = userRepository.findById(leaver.getId()).orElseThrow().getWithdrawalRequestedAt();

        userService.requestWithdrawal(leaver.getId());

        assertThat(userRepository.findById(leaver.getId()).orElseThrow().getWithdrawalRequestedAt()).isEqualTo(first);
        assertThat(memberEvents()).hasSize(1);
    }

    @Test
    @DisplayName("요청한 지 30일이 지나야 지운다")
    void 유예_기간() {
        User leaver = testUsers.create("leaver");
        userService.requestWithdrawal(leaver.getId());
        testWithdrawals.requestedDaysAgo(leaver, User.WITHDRAWAL_GRACE_PERIOD.toDays() - 1);

        withdrawalPurgeService.purgeExpired();
        assertThat(userRepository.existsById(leaver.getId())).isTrue();

        testWithdrawals.requestedDaysAgo(leaver, User.WITHDRAWAL_GRACE_PERIOD.toDays() + 1);
        testWithdrawals.purge(leaver);
    }

    @Test
    @DisplayName("목록을 읽은 뒤 취소한 회원은 잠근 뒤 다시 확인해 지우지 않는다")
    void 취소한_회원은_건너뛴다() {
        User member = testUsers.create("stayer");
        doReturn(List.of(member.getId())).when(userRepository).findWithdrawalExpiredIds(any(), anyLong(), any());

        withdrawalPurgeService.purgeExpired();

        assertThat(userRepository.existsById(member.getId())).isTrue();
    }

    @Test
    @DisplayName("한 명의 삭제가 실패해도 다음 사람은 지워지고, 실패한 사람은 다음 실행에서 지워진다")
    void 실패해도_다음_사람() {
        User first = testUsers.create("first");
        User second = testUsers.create("second");
        testWithdrawals.requestExpired(first);
        testWithdrawals.requestExpired(second);
        doThrow(new IllegalStateException("broken")).when(userBlockService).deleteAllOf(first.getId());

        withdrawalPurgeService.purgeExpired();

        assertThat(userRepository.existsById(first.getId())).isTrue();
        assertThat(userRepository.existsById(second.getId())).isFalse();

        org.mockito.Mockito.reset(userBlockService);
        testWithdrawals.purge(first);
    }

    @Test
    @DisplayName("유예 중에 로그인하면 409이고 토큰이 없다. 비밀번호가 틀리면 유예 중인지 드러나지 않는다")
    void 유예_중_로그인() throws Exception {
        User leaver = testUsers.create("leaver");
        userService.requestWithdrawal(leaver.getId());
        LocalDateTime deletionAt = userRepository.findById(leaver.getId()).orElseThrow().scheduledDeletionAt();

        MockHttpServletResponse response = login("leaver", PASSWORD, null);

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getCookies()).isEmpty();
        assertThat(this.<Boolean>read(response, "$.withdrawalPending")).isTrue();
        assertThat(this.<String>read(response, "$.message")).contains(DateTimeDisplay.date(deletionAt));
        assertThat(loginHistoryRepository.findAll()).extracting(LoginHistory::getResult)
                .containsExactly(LoginHistory.Result.WITHDRAWAL_PENDING);

        MockHttpServletResponse wrong = login("leaver", "Wrong9876!", true);
        assertThat(wrong.getStatus()).isEqualTo(401);
        assertThat(wrong.getContentAsString()).doesNotContain("withdrawalPending");
        assertThat(userRepository.findById(leaver.getId()).orElseThrow().isWithdrawalPending()).isTrue();
    }

    @Test
    @DisplayName("정지된 회원은 유예 중이어도 정지 안내가 먼저이고 취소되지 않는다")
    void 정지가_먼저() throws Exception {
        User leaver = testUsers.create("leaver");
        userService.requestWithdrawal(leaver.getId());
        userService.suspendUser(leaver.getId(), "1d");

        assertThat(login("leaver", PASSWORD, true).getStatus()).isEqualTo(403);
        assertThat(userRepository.findById(leaver.getId()).orElseThrow().isWithdrawalPending()).isTrue();
    }

    @Test
    @DisplayName("취소하고 로그인하면 발급한 토큰이 통하고 글, 좋아요, 팔로우가 그대로 돌아온다")
    void 취소() throws Exception {
        User leaver = testUsers.create("leaver");
        User other = testUsers.create("other");
        Post leaverPost = testPosts.create(leaver);
        Post otherPost = testPosts.create(other);
        testPosts.like(leaver, otherPost, LocalDateTime.now());
        Cookie otherCookie = testUsers.cookie(other);
        perform(put("/api/users/{id}/follow", other.getId()), testUsers.cookie(leaver));
        userService.requestWithdrawal(leaver.getId());
        assertThat(likeCount(otherPost, otherCookie)).isZero();

        MockHttpServletResponse response = login("leaver", PASSWORD, true);

        assertThat(response.getStatus()).isEqualTo(200);
        Cookie access = response.getCookie(AuthCookies.ACCESS);
        assertThat(perform(post("/api/auth/refresh"), access).getStatus()).isEqualTo(204);
        assertThat(perform(get("/profile/{id}", leaver.getId()), otherCookie).getStatus()).isEqualTo(200);
        assertThat(perform(get("/posts/{id}/modal", leaverPost.getId()), otherCookie).getStatus()).isEqualTo(200);
        assertThat(likeCount(otherPost, otherCookie)).isEqualTo(1);
        assertThat(followCounts(other, otherCookie)).containsEntry("followerCount", 1);
        assertThat(memberEvents()).extracting(MemberEvent::withdrawalPending).containsExactly(true, false);
        withdrawalPurgeService.purgeExpired();
        assertThat(userRepository.existsById(leaver.getId())).isTrue();
    }

    @Test
    @DisplayName("유예 중인 아이디로는 가입할 수 없다")
    void 아이디_중복() throws Exception {
        User leaver = testUsers.create("leaver");
        userService.requestWithdrawal(leaver.getId());

        MockHttpServletResponse response = perform(post("/api/users/signup")
                .param("username", "leaver").param("password", PASSWORD), null);

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString()).contains("이미 존재하는 ID");
    }

    @Test
    @DisplayName("유예 중인 회원은 로그인한 사람에게도 비로그인에게도 없는 회원이고, 숫자에서 빠진다")
    void 다른_사람에게_보이지_않는다() throws Exception {
        User leaver = testUsers.create("leaver");
        User viewer = testUsers.create("viewer");
        Post leaverPost = testPosts.create(leaver, "유예글");
        Post viewerPost = testPosts.create(viewer, "남는글");
        Cookie cookie = testUsers.cookie(viewer);
        Cookie leaverCookie = testUsers.cookie(leaver);

        long leaverRoot = comment(viewerPost, leaver, "유예 원댓글", null);
        comment(viewerPost, viewer, "유예 댓글의 답글", leaverRoot);
        long viewerRoot = comment(viewerPost, viewer, "남는 댓글 @leaver", null);
        long leaverReply = comment(viewerPost, leaver, "유예 답글", viewerRoot);
        long onLeaverPost = comment(leaverPost, viewer, "유예글의 댓글", null);
        testPosts.like(leaver, viewerPost, LocalDateTime.now());
        perform(put("/api/posts/{p}/comments/{c}/like", viewerPost.getId(), viewerRoot), leaverCookie);
        perform(put("/api/posts/{p}/like", leaverPost.getId()), cookie);
        perform(post("/api/posts/{p}/comments", viewerPost.getId()).contentType("application/json")
                .content("{\"content\":\"나중에 단 댓글\"}"), cookie);
        perform(put("/api/users/{id}/follow", viewer.getId()), leaverCookie);
        perform(put("/api/users/{id}/follow", leaver.getId()), cookie);
        User blocked = testUsers.create("blocked");
        perform(put("/api/users/{id}/block", blocked.getId()), cookie);
        User admin = testUsers.create("boss", User.Role.ADMIN);
        perform(post("/api/users/{id}/report", leaver.getId()).contentType("application/json")
                .content("{\"reason\":\"SPAM\"}"), cookie);
        when(notificationClient.recent(viewer.getId())).thenReturn(List.of(
                item(1, NotificationType.FOLLOW, leaver.getId(), null),
                item(2, NotificationType.POST_LIKE, blocked.getId(), leaverPost.getId()),
                item(3, NotificationType.FOLLOW, admin.getId(), null)));

        userService.requestWithdrawal(leaver.getId());
        perform(put("/api/users/{id}/block", leaver.getId()), testUsers.cookie(blocked));

        for (Cookie who : new Cookie[] {cookie, null}) {
            String label = who == null ? "비로그인" : "로그인";
            assertThat(perform(get("/profile/{id}", leaver.getId()), who).getStatus()).as(label).isEqualTo(404);
            assertThat(perform(get("/posts/{id}/modal", leaverPost.getId()), who).getStatus()).as(label)
                    .isEqualTo(404);
            assertThat(body(get("/"), who)).as(label).doesNotContain("유예글").contains("남는글");
            assertThat(body(get("/feed").param("author", leaver.getId().toString()), who)).as(label)
                    .doesNotContain("유예글");
            assertThat(body(get("/api/search").param("q", "leave"), who)).as(label)
                    .doesNotContain("\"leaver\"");
            assertThat(body(get("/posts/{id}/comments", viewerPost.getId()), who)).as(label)
                    .contains("남는 댓글").doesNotContain("유예 원댓글").doesNotContain("/profile/" + leaver.getId());
            assertThat(body(get("/posts/{p}/comments/{c}/replies", viewerPost.getId(), viewerRoot), who)).as(label)
                    .doesNotContain("유예 답글");
            assertThat(body(get("/posts/{p}/comments/{c}/replies", viewerPost.getId(), leaverRoot), who)).as(label)
                    .doesNotContain("유예 댓글의 답글");
            for (long hidden : List.of(leaverRoot, leaverReply)) {
                assertThat(perform(get("/posts/{p}/comments/{c}", viewerPost.getId(), hidden), who).getStatus())
                        .as(label).isEqualTo(404);
                assertThat(perform(get("/api/posts/{p}/comments/{c}/like/count", viewerPost.getId(), hidden), who)
                        .getStatus()).as(label).isEqualTo(404);
            }
            assertThat(perform(get("/api/posts/{p}/like/count", leaverPost.getId()), who).getStatus()).as(label)
                    .isEqualTo(404);
            assertThat(likeCount(viewerPost, who)).as(label).isZero();
            assertThat(this.<Integer>read(perform(get("/api/posts/{p}/comments/{c}/like/count",
                    viewerPost.getId(), viewerRoot), who), "$.likeCount")).as(label).isZero();
            for (String path : List.of("followers", "following", "follow")) {
                assertThat(perform(get("/api/users/{id}/" + path, leaver.getId()), who).getStatus())
                        .as(label + " " + path).isEqualTo(404);
            }
            for (String path : List.of("followers", "following")) {
                assertThat(body(get("/api/users/{id}/" + path, viewer.getId()), who)).as(label)
                        .doesNotContain("\"leaver\"");
            }
            assertThat(followCounts(viewer, who)).as(label)
                    .containsEntry("followerCount", 0).containsEntry("followingCount", 0);
            // 댓글 수: 남는 원 댓글과 새로 쓴 댓글 2개. 유예 중인 사람의 원 댓글, 답글, 그 원 댓글의 답글은 뺀다
            assertThat(body(get("/posts/{id}/modal", viewerPost.getId()), who)).as(label)
                    .contains("<span class=\"comment-count\">2</span>");
        }

        for (MockHttpServletRequestBuilder request : List.of(
                put("/api/users/{id}/follow", leaver.getId()), delete("/api/users/{id}/follow", leaver.getId()),
                put("/api/users/{id}/block", leaver.getId()), delete("/api/users/{id}/block", leaver.getId()),
                post("/api/users/{id}/report", leaver.getId()).contentType("application/json")
                        .content("{\"reason\":\"SPAM\"}"),
                put("/api/posts/{id}/like", leaverPost.getId()), put("/api/posts/{id}/bookmark", leaverPost.getId()),
                post("/api/posts/{id}/comments", leaverPost.getId()).contentType("application/json")
                        .content("{\"content\":\"댓글\"}"),
                put("/api/posts/{p}/comments/{c}/like", leaverPost.getId(), onLeaverPost),
                put("/api/posts/{p}/comments/{c}/like", viewerPost.getId(), leaverRoot),
                post("/api/posts/{id}/comments", viewerPost.getId()).contentType("application/json")
                        .content("{\"content\":\"답글\",\"parentId\":" + leaverRoot + "}"))) {
            MockHttpServletResponse response = perform(request, cookie);
            assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(404);
            assertThat(response.getContentAsString()).doesNotContain("정지");
        }
        assertThat(body(get("/api/users/me/blocks"), testUsers.cookie(blocked))).doesNotContain("\"leaver\"");
        assertThat(body(get("/api/notifications"), cookie)).doesNotContain("\"leaver\"").contains("\"boss\"")
                .doesNotContain("\"blocked\"");

        // 멘션은 링크도 알림도 없다
        jdbc.update("delete from notification_outbox");
        perform(post("/api/posts/{id}/comments", viewerPost.getId()).contentType("application/json")
                .content("{\"content\":\"@leaver 안녕\"}"), testUsers.cookie(admin));
        assertThat(outboxRepository.findAll()).allSatisfy(row ->
                assertThat(row.getPayload()).doesNotContain("MENTION"));

        // 관리자는 삭제 전까지 보고 제재할 수 있다
        Cookie adminCookie = testUsers.cookie(admin);
        assertThat(body(get("/admin/reports"), adminCookie)).contains("leaver");
        assertThat(body(get("/admin/reports/users/{id}", leaver.getId()), adminCookie)).contains("leaver");
        assertThat(body(get("/admin/users/{id}/content", leaver.getId()), adminCookie))
                .contains("유예글").contains("유예 원댓글");
        assertThat(perform(patch("/api/users/suspend/{id}", leaver.getId()).param("duration", "1d"), adminCookie)
                .getStatus()).isEqualTo(200);
        assertThat(perform(patch("/api/users/unsuspend/{id}", leaver.getId()), adminCookie).getStatus())
                .isEqualTo(200);
    }

    private static NotificationItem item(long id, NotificationType type, Long actorId, Long postId) {
        return new NotificationItem(id, type, actorId, postId, null, LocalDateTime.now(), false);
    }

    private long comment(Post post, User author, String content, Long parentId) {
        jdbc.update("insert into comment(content,user_id,post_id,parent_id,created_at) values(?,?,?,?,?)",
                content, author.getId(), post.getId(), parentId, LocalDateTime.now());
        return jdbc.queryForObject("select max(id) from comment", Long.class);
    }

    private int likeCount(Post post, Cookie cookie) throws Exception {
        return read(perform(get("/api/posts/{id}/like/count", post.getId()), cookie), "$.likeCount");
    }

    private Map<String, Object> followCounts(User user, Cookie cookie) throws Exception {
        return read(perform(get("/api/users/{id}/follow", user.getId()), cookie), "$");
    }

    private List<MemberEvent> memberEvents() {
        return outboxRepository.findAll().stream()
                .filter(row -> row.getTopic().equals(MemberTopic.NAME))
                .map(row -> eventJson.read(row.getPayload(), MemberEvent.class))
                .toList();
    }

    private long count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Long.class);
    }

    private MockHttpServletResponse login(String username, String password, Boolean cancel) throws Exception {
        String body = "{\"username\":\"" + username + "\",\"password\":\"" + password + "\""
                + (cancel == null ? "" : ",\"cancelWithdrawal\":" + cancel) + "}";
        return perform(post("/api/users/login").contentType("application/json").content(body), null);
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder request, Cookie cookie) throws Exception {
        if (cookie != null) {
            request.cookie(cookie);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private String body(MockHttpServletRequestBuilder request, Cookie cookie) throws Exception {
        MockHttpServletResponse response = perform(request, cookie);
        assertThat(response.getStatus()).isEqualTo(200);
        return response.getContentAsString();
    }

    private <T> T read(MockHttpServletResponse response, String path) throws UnsupportedEncodingException {
        return JsonPath.read(response.getContentAsString(), path);
    }
}
