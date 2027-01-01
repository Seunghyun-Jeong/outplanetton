package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.example.messages.json.EventJson;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationTopic;
import com.example.messages.support.ConcurrentRequests;
import com.example.sns.entity.User;
import com.example.sns.repository.OutboxRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.support.TestUsers;
import java.util.List;
import java.util.Map;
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
 * 팔로우와 차단이 동시에 와도 차단 뒤에 팔로우가 남지 않는지.
 * H2와 MySQL은 잠금 동작이 달라 BlockConcurrencyMySqlTest가 같은 테스트를 MySQL에서 한 번 더 돌린다.
 */
@SpringBootTest
@AutoConfigureMockMvc
class BlockConcurrencyTest {

    private static final int THREADS = 8;
    private static final int ROUNDS = 20;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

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
        me = testUsers.create("bcme");
        other = testUsers.create("bcother");
    }

    @AfterEach
    void tearDown() {
        clear();
        // 차단이 회원 버전을 올려, 만들 때의 엔티티로 지우면 낙관적 락에 걸린다
        userRepository.deleteById(me.getId());
        userRepository.deleteById(other.getId());
    }

    @Test
    @DisplayName("서로의 팔로우와 한쪽의 차단을 동시에 보내도 오류가 없고 팔로우가 남지 않는다")
    void 팔로우와_차단() throws Exception {
        for (int i = 0; i < ROUNDS; i++) {
            clear();

            Map<String, Long> responses = ConcurrentRequests.send(mockMvc, THREADS, n -> switch (n % 4) {
                case 0 -> follow(me, other);
                case 1 -> follow(other, me);
                default -> block(n % 4 == 2 ? me : other, n % 4 == 2 ? other : me);
            }, response -> String.valueOf(response.getStatus()));

            assertThat(responses.keySet()).isSubsetOf("200", "404");
            assertThat(count("follow")).isZero();
            assertThat(count("user_block")).isEqualTo(2);
            // 만든 팔로우 알림은 모두 취소되어야 한다
            assertThat(events(NotificationEvent.Action.CREATE))
                    .isEqualTo(events(NotificationEvent.Action.CANCEL));
        }
    }

    @Test
    @DisplayName("한쪽만 차단할 때도 상대의 팔로우가 남지 않는다")
    void 한쪽_차단() throws Exception {
        for (int i = 0; i < ROUNDS; i++) {
            clear();
            User blocker = i % 2 == 0 ? me : other;
            User target = i % 2 == 0 ? other : me;

            Map<String, Long> responses = ConcurrentRequests.send(mockMvc, THREADS, n -> switch (n % 3) {
                case 0 -> follow(blocker, target);
                case 1 -> follow(target, blocker);
                default -> block(blocker, target);
            }, response -> String.valueOf(response.getStatus()));

            assertThat(responses.keySet()).isSubsetOf("200", "404");
            assertThat(count("follow")).isZero();
            assertThat(count("user_block")).isEqualTo(1);
        }
    }

    private void clear() {
        jdbcTemplate.update("DELETE FROM user_block");
        jdbcTemplate.update("DELETE FROM follow");
        outboxRepository.deleteAllInBatch();
    }

    private long count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private long events(NotificationEvent.Action action) {
        return outboxRepository.findAll().stream()
                .filter(row -> NotificationTopic.NAME.equals(row.getTopic()))
                .map(row -> eventJson.read(row.getPayload(), NotificationEvent.class))
                .filter(event -> event.action() == action)
                .count();
    }

    private MockHttpServletRequestBuilder follow(User follower, User target) {
        return put("/api/users/{id}/follow", target.getId()).cookie(testUsers.cookie(follower));
    }

    private MockHttpServletRequestBuilder block(User blocker, User target) {
        return put("/api/users/{id}/block", target.getId()).cookie(testUsers.cookie(blocker));
    }
}
