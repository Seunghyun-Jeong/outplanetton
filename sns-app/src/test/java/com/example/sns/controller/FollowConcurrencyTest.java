package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.json.EventJson;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationTopic;
import com.example.messages.support.ConcurrentRequests;
import com.example.sns.entity.User;
import com.example.sns.repository.FollowRepository;
import com.example.sns.repository.OutboxRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.support.TestUsers;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 팔로우, 취소 요청이 동시에 와도 오류 없이 행과 알림 이벤트가 맞는지 확인한다.
 *
 * HTTP로 보내고 트랜잭션으로 감싸지 않는 이유는 LikeConcurrencyTest와 같다.
 * H2와 MySQL은 잠금 동작이 달라 FollowConcurrencyMySqlTest가 같은 테스트를 MySQL에서 한 번 더 돌린다.
 */
@SpringBootTest
@AutoConfigureMockMvc
class FollowConcurrencyTest {

    private static final int THREADS = 8;
    /** 한 번으로는 겹치지 않고 지나갈 수 있어 반복한다 */
    private static final int ROUNDS = 20;
    /** 팔로우와 취소를 섞을 때는 이어서 보내, 행이 있을 때와 없을 때가 모두 나오게 한다 */
    private static final int BURSTS = 5;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private FollowRepository followRepository;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private EventJson eventJson;

    @Autowired
    private TestUsers testUsers;

    private User me;
    private User other;

    @BeforeEach
    void setUp() {
        me = testUsers.create("fcme");
        other = testUsers.create("fcother");
    }

    @AfterEach
    void tearDown() {
        clear();
        userRepository.delete(me);
        userRepository.delete(other);
    }

    @Test
    @DisplayName("같은 사람을 동시에 팔로우해도 모두 성공하고 한 행과 알림 이벤트 한 건만 남는다")
    void 팔로우_동시_요청() throws Exception {
        List<Round> rounds = new ArrayList<>();
        for (int i = 0; i < ROUNDS; i++) {
            clear();
            Map<String, Long> responses = ConcurrentRequests.send(
                    mockMvc, THREADS, n -> follow(me, other), FollowConcurrencyTest::statusFollowingAndCount);
            rounds.add(new Round(responses, followRepository.count(), actions(me, other)));
        }

        assertThat(rounds).containsOnly(new Round(
                Map.of(ok(true, 1), (long) THREADS), 1, List.of(NotificationEvent.Action.CREATE)));
    }

    @Test
    @DisplayName("팔로우 취소를 동시에 보내도 모두 성공하고 취소 이벤트는 한 건이다")
    void 취소_동시_요청() throws Exception {
        List<Round> rounds = new ArrayList<>();
        for (int i = 0; i < ROUNDS; i++) {
            clear();
            mockMvc.perform(follow(me, other)).andExpect(status().isOk());
            Map<String, Long> responses = ConcurrentRequests.send(
                    mockMvc, THREADS, n -> unfollow(me, other), FollowConcurrencyTest::statusFollowingAndCount);
            rounds.add(new Round(responses, followRepository.count(), actions(me, other)));
        }

        assertThat(rounds).containsOnly(new Round(Map.of(ok(false, 0), (long) THREADS), 0,
                List.of(NotificationEvent.Action.CREATE, NotificationEvent.Action.CANCEL)));
    }

    @Test
    @DisplayName("팔로우와 취소가 섞여 동시에 와도 모두 성공하고 알림 이벤트가 남은 행과 맞는다")
    void 팔로우와_취소_동시_요청() throws Exception {
        for (int i = 0; i < ROUNDS; i++) {
            clear();
            // 있는 행을 지우는 경우도 나오게 절반은 팔로우한 상태에서 시작한다
            if (i % 2 == 0) {
                mockMvc.perform(follow(me, other)).andExpect(status().isOk());
            }
            for (int burst = 0; burst < BURSTS; burst++) {
                // 응답의 팔로워 수는 읽는 시점에 따라 달라 상태 코드와 following만 본다
                Map<String, Long> responses = send(n -> n % 2 == 0 ? follow(me, other) : unfollow(me, other));

                assertThat(responses).isEqualTo(Map.of(
                        "200 following=true", (long) THREADS / 2, "200 following=false", (long) THREADS / 2));
                long rows = followRepository.count();
                List<NotificationEvent.Action> actions = actions(me, other);
                assertThat(rows).isBetween(0L, 1L);
                // 생성과 취소가 번갈아 저장돼야 하고, 마지막 것이 지금 행 상태와 같아야 한다
                for (int e = 0; e < actions.size(); e++) {
                    assertThat(actions.get(e)).as("이벤트 %s", actions)
                            .isEqualTo(e % 2 == 0 ? NotificationEvent.Action.CREATE : NotificationEvent.Action.CANCEL);
                }
                assertThat(actions.size() % 2).isEqualTo((int) rows);
            }
        }
    }

    @Test
    @DisplayName("두 사람이 서로 동시에 팔로우하고 취소해도 모두 성공한다")
    void 서로_팔로우_동시_요청() throws Exception {
        for (int i = 0; i < ROUNDS; i++) {
            clear();

            Map<String, Long> followed = send(n -> n % 2 == 0 ? follow(me, other) : follow(other, me));

            assertThat(followed).isEqualTo(Map.of("200 following=true", (long) THREADS));
            assertThat(followRepository.count()).isEqualTo(2);
            assertThat(actions(me, other)).containsExactly(NotificationEvent.Action.CREATE);
            assertThat(actions(other, me)).containsExactly(NotificationEvent.Action.CREATE);

            Map<String, Long> unfollowed = send(n -> n % 2 == 0 ? unfollow(me, other) : unfollow(other, me));

            assertThat(unfollowed).isEqualTo(Map.of("200 following=false", (long) THREADS));
            assertThat(followRepository.count()).isZero();
            assertThat(actions(me, other))
                    .containsExactly(NotificationEvent.Action.CREATE, NotificationEvent.Action.CANCEL);
            assertThat(actions(other, me))
                    .containsExactly(NotificationEvent.Action.CREATE, NotificationEvent.Action.CANCEL);
        }
    }

    private void clear() {
        followRepository.deleteAllInBatch();
        outboxRepository.deleteAllInBatch();
    }

    private MockHttpServletRequestBuilder follow(User follower, User target) {
        return put("/api/users/{id}/follow", target.getId()).cookie(testUsers.cookie(follower));
    }

    private MockHttpServletRequestBuilder unfollow(User follower, User target) {
        return delete("/api/users/{id}/follow", target.getId()).cookie(testUsers.cookie(follower));
    }

    private Map<String, Long> send(IntFunction<MockHttpServletRequestBuilder> request) throws Exception {
        return ConcurrentRequests.send(mockMvc, THREADS, request, FollowConcurrencyTest::statusAndFollowing);
    }

    private static String statusAndFollowing(MockHttpServletResponse response) {
        String body = ConcurrentRequests.body(response);
        return response.getStatus() + " " + (response.getStatus() == 200
                ? "following=" + JsonPath.<Boolean>read(body, "$.following")
                : body);
    }

    private static String statusFollowingAndCount(MockHttpServletResponse response) {
        return statusAndFollowing(response) + (response.getStatus() == 200
                ? " followerCount=" + JsonPath.<Integer>read(ConcurrentRequests.body(response), "$.followerCount")
                : "");
    }

    /** 키 순서는 실행마다 다를 수 있어 응답 본문 그대로 비교하지 않고 고정한 모양으로 바꾼다 */
    private static String ok(boolean following, long followerCount) {
        return "200 following=" + following + " followerCount=" + followerCount;
    }

    /** follower가 target에게 보낸 팔로우 알림 이벤트의 종류, 저장된 순서대로 */
    private List<NotificationEvent.Action> actions(User follower, User target) {
        return outboxRepository.findAll().stream()
                .sorted(Comparator.comparing(row -> row.getId()))
                .filter(row -> NotificationTopic.NAME.equals(row.getTopic()))
                .map(row -> eventJson.read(row.getPayload(), NotificationEvent.class))
                .filter(event -> follower.getId().equals(event.actorId())
                        && target.getId().equals(event.recipientId()))
                .map(NotificationEvent::action)
                .toList();
    }

    private record Round(Map<String, Long> responses, long rows, List<NotificationEvent.Action> actions) {
    }
}
