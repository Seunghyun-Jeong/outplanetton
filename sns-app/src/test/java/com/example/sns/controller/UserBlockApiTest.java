package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.notification.NotificationEvent;
import com.example.sns.entity.User;
import com.example.sns.service.UserService;
import com.example.sns.support.TestWithdrawals;
import com.example.sns.support.TestUsers;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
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

/** 차단, 해제, 차단 목록 API와 차단에 따라오는 팔로우 정리 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@RecordApplicationEvents
class UserBlockApiTest {

    @Autowired
    private TestWithdrawals testWithdrawals;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private UserService userService;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private ApplicationEvents events;

    @Test
    @DisplayName("차단과 해제를 여러 번 보내도 결과가 같다")
    void 중복_요청() throws Exception {
        User me = testUsers.create("bme");
        User target = testUsers.create("btarget");

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(put("/api/users/{id}/block", target.getId()).cookie(testUsers.cookie(me)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.blocked").value(true));
        }
        assertThat(blocks()).isEqualTo(1);

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(delete("/api/users/{id}/block", target.getId()).cookie(testUsers.cookie(me)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.blocked").value(false));
        }
        assertThat(blocks()).isZero();
    }

    @Test
    @DisplayName("자기 자신과 관리자는 차단할 수 없고, 없는 회원은 404이며, 정지된 회원은 차단할 수 있다")
    void 차단_대상() throws Exception {
        User me = testUsers.create("bme");
        User admin = testUsers.create("badmin", User.Role.ADMIN);
        User suspended = testUsers.create("bbanned");
        suspended.setSuspendedUntil(LocalDateTime.now().plusDays(1));

        mockMvc.perform(put("/api/users/{id}/block", me.getId()).cookie(testUsers.cookie(me)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/users/{id}/block", admin.getId()).cookie(testUsers.cookie(me)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("관리자는 차단할 수 없습니다."));
        mockMvc.perform(put("/api/users/{id}/block", 999999L).cookie(testUsers.cookie(me)))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/users/{id}/block", 999999L).cookie(testUsers.cookie(me)))
                .andExpect(status().isNotFound());
        assertThat(blocks()).isZero();

        mockMvc.perform(put("/api/users/{id}/block", suspended.getId()).cookie(testUsers.cookie(me)))
                .andExpect(status().isOk());
        assertThat(blocks()).isEqualTo(1);
    }

    @Test
    @DisplayName("로그인하지 않으면 차단, 해제, 차단 목록이 401이다")
    void 비로그인() throws Exception {
        User target = testUsers.create("btarget");

        mockMvc.perform(put("/api/users/{id}/block", target.getId())).andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/users/{id}/block", target.getId())).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/users/me/blocks")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("차단하면 양방향 팔로우가 끊기고 끊긴 팔로우마다 알림 취소 이벤트가 나가며, 해제해도 되살아나지 않는다")
    void 팔로우_정리() throws Exception {
        User me = testUsers.create("bme");
        User target = testUsers.create("btarget");
        User third = testUsers.create("bthird");
        follow(me, target);
        follow(target, me);
        follow(third, target);
        events.clear();

        block(me, target);
        block(me, target);

        assertThat(follows()).isEqualTo(1);
        assertThat(events.stream(NotificationEvent.class)
                .filter(e -> e.action() == NotificationEvent.Action.CANCEL)
                .map(e -> e.actorId() + ">" + e.recipientId()))
                .containsExactlyInAnyOrder(me.getId() + ">" + target.getId(), target.getId() + ">" + me.getId());

        mockMvc.perform(delete("/api/users/{id}/block", target.getId()).cookie(testUsers.cookie(me)))
                .andExpect(status().isOk());
        assertThat(follows()).isEqualTo(1);
    }

    @Test
    @DisplayName("차단 목록은 내가 차단한 사람만 최근 순으로 20명씩 준다")
    void 차단_목록() throws Exception {
        User me = testUsers.create("bme");
        User other = testUsers.create("bother");
        List<Long> targets = new ArrayList<>();
        for (int i = 0; i < 23; i++) {
            User target = testUsers.create("bl" + i);
            block(me, target);
            targets.add(0, target.getId());
        }
        block(other, me);

        String first = blockList(me, "");
        String last = "?beforeAt=" + JsonPath.<String>read(first, "$.users[19].followedAt")
                + "&beforeId=" + JsonPath.<Integer>read(first, "$.users[19].followId");
        String second = blockList(me, last);

        List<Integer> ids = new ArrayList<>(JsonPath.<List<Integer>>read(first, "$.users[*].id"));
        ids.addAll(JsonPath.<List<Integer>>read(second, "$.users[*].id"));
        assertThat(ids).extracting(Integer::longValue).containsExactlyElementsOf(targets);
        assertThat(JsonPath.<Boolean>read(first, "$.hasNext")).isTrue();
        assertThat(JsonPath.<Boolean>read(second, "$.hasNext")).isFalse();
    }

    @Test
    @DisplayName("탈퇴하면 그 사람이 낀 차단이 양방향 모두 지워진다")
    void 탈퇴() throws Exception {
        User leaver = testUsers.create("bleaver");
        User a = testUsers.create("busera");
        User b = testUsers.create("buserb");
        block(leaver, a);
        block(b, leaver);
        block(a, b);
        entityManager.flush();
        entityManager.clear();

        testWithdrawals.withdrawAndPurge(leaver);
        entityManager.flush();

        assertThat(blocks()).isEqualTo(1);
    }

    private void block(User blocker, User target) throws Exception {
        mockMvc.perform(put("/api/users/{id}/block", target.getId()).cookie(testUsers.cookie(blocker)))
                .andExpect(status().isOk());
    }

    private void follow(User follower, User target) throws Exception {
        mockMvc.perform(put("/api/users/{id}/follow", target.getId()).cookie(testUsers.cookie(follower)))
                .andExpect(status().isOk());
    }

    private String blockList(User user, String query) throws Exception {
        return mockMvc.perform(get("/api/users/me/blocks" + query).cookie(testUsers.cookie(user)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private long blocks() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_block", Long.class);
    }

    private long follows() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM follow", Long.class);
    }
}
