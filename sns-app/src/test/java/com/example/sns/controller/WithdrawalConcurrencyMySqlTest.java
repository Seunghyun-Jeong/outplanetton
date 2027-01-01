package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;

import com.example.messages.json.EventJson;
import com.example.messages.member.MemberEvent;
import com.example.messages.member.MemberTopic;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.DeletedTarget;
import com.example.messages.notification.NotificationTopic;
import com.example.messages.support.ConcurrentRequests;
import com.example.messages.support.MySqlTestContainer;
import com.example.sns.entity.Outbox;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.OutboxRepository;
import com.example.sns.service.WithdrawalPurgeService;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import com.example.sns.support.TestWithdrawals;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;

/**
 * 서로의 글에 좋아요 등이 얽힌 두 회원이 동시에 탈퇴하는 경우. 행 잠금의 순서가 걸려 MySQL에서만 확인한다.
 * 컨테이너를 멈추지 않는 이유는 FollowConcurrencyMySqlTest와 같다.
 */
@SpringBootTest
@AutoConfigureMockMvc
class WithdrawalConcurrencyMySqlTest {

    /** 데드락은 매번 나지 않아 반복한다 */
    private static final int ROUNDS = 20;

    private static final List<String> TABLES = List.of("user", "post", "comment", "post_like", "comment_like",
            "post_bookmark", "follow", "user_block", "report");

    private static final GenericContainer<?> MYSQL = MySqlTestContainer.create("sns_leave", "leavetest", "leave-test");

    @DynamicPropertySource
    static void mysql(DynamicPropertyRegistry registry) {
        MySqlTestContainer.useAsDataSource(registry, MYSQL, "sns_leave", "leavetest", "leave-test");
    }

    @Autowired
    private TestWithdrawals testWithdrawals;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private WithdrawalPurgeService withdrawalPurgeService;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private EventJson eventJson;

    @Test
    @DisplayName("서로 얽힌 두 회원이 동시에 탈퇴해도 둘 다 성공하고, 남는 행 없이 탈퇴 이벤트가 대상마다 한 번씩 저장된다")
    void 동시_탈퇴() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            outboxRepository.deleteAllInBatch();
            User a = testUsers.create("wa" + round);
            User b = testUsers.create("wb" + round);
            Post postA = testPosts.create(a);
            Post postB = testPosts.create(b);
            long replyOnA = relate(b, a, postA);
            relate(a, b, postB);

            List<User> users = List.of(a, b);
            Map<String, Long> responses = ConcurrentRequests.send(mockMvc, 2,
                    n -> delete("/api/users/me").cookie(testUsers.cookie(users.get(n))),
                    response -> String.valueOf(response.getStatus()));

            assertThat(responses).as("%d번째", round).isEqualTo(Map.of("200", 2L));
            testWithdrawals.requestedDaysAgo(a, User.WITHDRAWAL_GRACE_PERIOD.toDays() + 1);
            testWithdrawals.requestedDaysAgo(b, User.WITHDRAWAL_GRACE_PERIOD.toDays() + 1);
            withdrawalPurgeService.purgeExpired();

            TABLES.forEach(table -> assertThat(jdbc.queryForObject("select count(*) from " + table, Long.class))
                    .as(table).isZero());
            assertEvents(a, b, postA, postB, replyOnA);
        }
    }

    /**
     * from이 to와 to의 글에 남길 수 있는 것을 모두 남긴다.
     *
     * @return to의 댓글에 from이 단 답글의 id
     */
    private long relate(User from, User to, Post post) {
        jdbc.update("insert into post_like(user_id,post_id,liked_at) values(?,?,now(6))", from.getId(), post.getId());
        jdbc.update("insert into post_bookmark(user_id,post_id,saved_at) values(?,?,now(6))", from.getId(),
                post.getId());
        comment(from, post, null);
        long commentOfTo = comment(to, post, null);
        jdbc.update("insert into comment_like(user_id,comment_id,liked_at) values(?,?,now(6))", from.getId(),
                commentOfTo);
        long reply = comment(from, post, commentOfTo);
        jdbc.update("insert into follow(follower_id,following_id,followed_at) values(?,?,now(6))", from.getId(),
                to.getId());
        jdbc.update("insert into user_block(blocker_id,blocked_id,blocked_at) values(?,?,now(6))", from.getId(),
                to.getId());
        jdbc.update("insert into report(reporter_id,target_user_id,reason,status,created_at) "
                + "values(?,?,'SPAM','PENDING',now(6))", from.getId(), to.getId());
        return reply;
    }

    private long comment(User author, Post post, Long parentId) {
        jdbc.update("insert into comment(content,user_id,post_id,parent_id,created_at) values('c',?,?,?,now(6))",
                author.getId(), post.getId(), parentId);
        return jdbc.queryForObject("select max(id) from comment", Long.class);
    }

    private void assertEvents(User a, User b, Post postA, Post postB, long replyOnA) {
        assertThat(events(MemberTopic.NAME, MemberEvent.class).stream().filter(MemberEvent::withdrawalPending))
                .extracting(MemberEvent::memberId).containsExactlyInAnyOrder(a.getId(), b.getId());
        assertThat(events(MemberTopic.NAME, MemberEvent.class).stream().filter(MemberEvent::withdrawn))
                .extracting(MemberEvent::memberId).containsExactlyInAnyOrder(a.getId(), b.getId());
        // id가 작은 a를 먼저 지운다. a의 댓글에 b가 단 답글만 알림 대상 삭제로 나가고, 반대 방향의 답글은 그때 함께 지워진다
        assertThat(events(NotificationTopic.NAME, NotificationEvent.class).stream()
                .map(NotificationEvent::deletedTarget).filter(Objects::nonNull))
                .containsExactlyInAnyOrder(
                        new DeletedTarget(DeletedTarget.Kind.USER, a.getId()),
                        new DeletedTarget(DeletedTarget.Kind.USER, b.getId()),
                        new DeletedTarget(DeletedTarget.Kind.POST, postA.getId()),
                        new DeletedTarget(DeletedTarget.Kind.POST, postB.getId()),
                        new DeletedTarget(DeletedTarget.Kind.COMMENT, replyOnA));
    }

    private <T> List<T> events(String topic, Class<T> type) {
        return outboxRepository.findAll().stream()
                .filter(row -> row.getTopic().equals(topic))
                .map(Outbox::getPayload)
                .map(payload -> eventJson.read(payload, type))
                .toList();
    }
}
