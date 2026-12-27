package com.example.sns.controller;

import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationType;
import com.example.sns.entity.Follow;
import com.example.sns.entity.User;
import com.example.sns.repository.FollowRepository;
import com.example.sns.support.TestUsers;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 팔로우 / 알림 API 테스트.
 * 로그인 상태는 실제 로그인처럼 JWT 쿠키를 실어서 만든다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@RecordApplicationEvents
class FollowApiTest {

    @Autowired
    private ApplicationEvents events;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private FollowRepository followRepository;

    @Autowired
    private TestUsers testUsers;

    private User me;
    private User other;
    private Cookie myCookie;

    @BeforeEach
    void setUp() {
        me = testUsers.create("tester1");
        other = testUsers.create("tester2");
        myCookie = testUsers.cookie(me);
    }

    @Test
    @DisplayName("로그인하지 않으면 팔로우하거나 취소할 수 없다")
    void 비로그인_팔로우는_401() throws Exception {
        mockMvc.perform(put("/api/users/{id}/follow", other.getId()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/users/{id}/follow", other.getId()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("팔로우와 취소는 같은 요청을 두 번 보내도 결과가 같다")
    void 팔로우와_취소는_멱등() throws Exception {
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(put("/api/users/{id}/follow", other.getId()).cookie(myCookie))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.following").value(true))
                    .andExpect(jsonPath("$.followerCount").value(1));
        }
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(delete("/api/users/{id}/follow", other.getId()).cookie(myCookie))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.following").value(false))
                    .andExpect(jsonPath("$.followerCount").value(0));
        }
    }

    @Test
    @DisplayName("정지된 상대는 팔로우도 취소도 400을 준다")
    void 정지된_상대는_400() throws Exception {
        other.setSuspendedUntil(LocalDateTime.now().plusDays(1));

        mockMvc.perform(put("/api/users/{id}/follow", other.getId()).cookie(myCookie))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("이용이 정지된 유저입니다."));
        mockMvc.perform(delete("/api/users/{id}/follow", other.getId()).cookie(myCookie))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("이용이 정지된 유저입니다."));
    }

    @Test
    @DisplayName("자기 자신을 팔로우하면 400을 준다")
    void 자기자신_팔로우는_400() throws Exception {
        mockMvc.perform(put("/api/users/{id}/follow", me.getId()).cookie(myCookie))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("자기 자신은 팔로우할 수 없습니다."));
    }

    @Test
    @DisplayName("팔로우하면 상대의 팔로워 목록에 내가 보인다")
    void 팔로워_목록에_보인다() throws Exception {
        mockMvc.perform(put("/api/users/{id}/follow", other.getId()).cookie(myCookie));

        mockMvc.perform(get("/api/users/{id}/followers", other.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.users[0].username").value("tester1"));
    }

    @Test
    @DisplayName("팔로워와 팔로잉 목록의 프로필 사진은 첫 페이지와 다음 페이지 모두 사진 호스트 주소다")
    void 팔로우_목록의_사진_주소() throws Exception {
        me.setProfileImageUrl("/uploads/me.png");
        other.setProfileImageUrl("/uploads/other.png");
        mockMvc.perform(put("/api/users/{id}/follow", other.getId()).cookie(myCookie));

        assertPhoto("followers", other, "http://img.test/uploads/me.png");
        assertPhoto("following", me, "http://img.test/uploads/other.png");
    }

    private void assertPhoto(String list, User owner, String expected) throws Exception {
        mockMvc.perform(get("/api/users/{id}/" + list, owner.getId()))
                .andExpect(jsonPath("$.users[0].profileImageUrl").value(expected));
        mockMvc.perform(get("/api/users/{id}/" + list, owner.getId())
                        .param("beforeAt", LocalDateTime.now().plusDays(1).toString())
                        .param("beforeId", String.valueOf(Long.MAX_VALUE)))
                .andExpect(jsonPath("$.users[0].profileImageUrl").value(expected));
    }

    @Test
    @DisplayName("팔로워 목록은 20명씩 받고, 받은 마지막 사람을 넘기면 이어서 받는다")
    void 팔로워_목록을_이어서_받는다() throws Exception {
        LocalDateTime base = LocalDateTime.now();
        for (int i = 0; i < 21; i++) {
            Follow follow = new Follow();
            follow.setFollower(testUsers.create("fan" + i));
            follow.setFollowing(other);
            follow.setFollowedAt(base.plusSeconds(i));
            followRepository.save(follow);
        }

        String first = mockMvc.perform(get("/api/users/{id}/followers", other.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.users.length()").value(20))
                .andExpect(jsonPath("$.users[0].username").value("fan20"))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andReturn().getResponse().getContentAsString();

        // 화면이 하는 그대로, 응답에 담긴 마지막 사람의 값을 다음 요청에 넘긴다
        mockMvc.perform(get("/api/users/{id}/followers", other.getId())
                        .param("beforeAt", JsonPath.<String>read(first, "$.users[19].followedAt"))
                        .param("beforeId", String.valueOf(JsonPath.<Integer>read(first, "$.users[19].followId"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.users.length()").value(1))
                .andExpect(jsonPath("$.users[0].username").value("fan0"))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @DisplayName("팔로우하면 상대에게 가는 알림 생성 이벤트가, 취소하면 취소 이벤트가 나간다")
    void 팔로우_알림() throws Exception {
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(put("/api/users/{id}/follow", other.getId()).cookie(myCookie));
        }
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(delete("/api/users/{id}/follow", other.getId()).cookie(myCookie));
        }

        assertThat(events.stream(NotificationEvent.class))
                .extracting(NotificationEvent::action, NotificationEvent::type,
                        NotificationEvent::recipientId, NotificationEvent::actorId)
                .containsExactly(
                        tuple(NotificationEvent.Action.CREATE, NotificationType.FOLLOW, other.getId(), me.getId()),
                        tuple(NotificationEvent.Action.CANCEL, NotificationType.FOLLOW, other.getId(), me.getId()));
    }

    @Test
    @DisplayName("로그인하지 않으면 알림 목록을 볼 수 없다")
    void 비로그인_알림조회는_401() throws Exception {
        mockMvc.perform(get("/api/notifications"))
                .andExpect(status().isUnauthorized());
    }

    // 탭 전환은 페이지를 다시 불러오지 않고 /feed 조각의 첫 페이지로 컨테이너를 갈아 끼운다.
    // 그래서 팔로잉 빈 안내문이 조각의 첫 페이지에 실려 와야 한다.

    @Test
    @DisplayName("팔로우가 없으면 팔로잉 피드 조각의 첫 페이지에 안내문이 실린다")
    void 팔로잉_조각_첫페이지_빈안내문() throws Exception {
        mockMvc.perform(get("/feed").param("tab", "following").param("page", "0").cookie(myCookie))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("아직 팔로우한 사람이 없습니다")));
    }

    @Test
    @DisplayName("다음 묶음이 비어 있는 것은 끝에 닿은 것이라 안내문을 싣지 않는다")
    void 팔로잉_조각_다음묶음은_안내문없음() throws Exception {
        // 다음 묶음 요청은 받은 마지막 글의 작성 시각과 id를 함께 보낸다
        mockMvc.perform(get("/feed").param("tab", "following")
                        .param("beforeAt", LocalDateTime.now().toString())
                        .param("beforeId", "1")
                        .cookie(myCookie))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("아직 팔로우한 사람이 없습니다"))));
    }

    @Test
    @DisplayName("전체 탭 조각에는 팔로잉 안내문이 실리지 않는다")
    void 전체_조각은_안내문없음() throws Exception {
        mockMvc.perform(get("/feed").param("tab", "all").cookie(myCookie))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("아직 팔로우한 사람이 없습니다"))));
    }
}
