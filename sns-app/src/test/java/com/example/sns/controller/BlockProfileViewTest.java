package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sns.entity.User;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 차단 관계에 따른 프로필 화면 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class BlockProfileViewTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    private User me;
    private User target;

    @BeforeEach
    void setUp() {
        me = testUsers.create("pme");
        target = testUsers.create("ptarget");
        testPosts.create(target, "target-글");
    }

    @Test
    @DisplayName("다른 사람 프로필의 더보기 메뉴에 차단하기가 있고, 관리자 프로필에서는 비활성화한다")
    void 차단하기_버튼() throws Exception {
        User admin = testUsers.create("padmin", User.Role.ADMIN);

        assertThat(profile(target, me)).containsPattern("<button[^>]*id=\"blockBtn\"[^>]*>차단하기")
                .doesNotContainPattern("<button[^>]*id=\"blockBtn\"[^>]*disabled");
        assertThat(profile(admin, me)).containsPattern("<button[^>]*id=\"blockBtn\"[^>]*disabled");
        assertThat(profile(me, me)).doesNotContain("id=\"blockBtn\"").contains("id=\"openBlockList\"");
        assertThat(profile(target, null)).doesNotContain("id=\"blockBtn\"", "id=\"openBlockList\"");
    }

    @Test
    @DisplayName("정지된 사람도 더보기 메뉴에서 차단할 수 있다")
    void 정지된_프로필() throws Exception {
        target.setSuspendedUntil(LocalDateTime.now().plusDays(1));

        assertThat(profile(target, me)).contains("id=\"blockBtn\"", "이용이 정지된 유저입니다.");
    }

    @Test
    @DisplayName("내가 차단한 사람의 프로필은 이름과 사진, 차단 해제 버튼만 보인다")
    void 내가_차단() throws Exception {
        block(me, target);

        assertBlockedByMe(profile(target, me));
    }

    @Test
    @DisplayName("나를 차단한 사람의 프로필은 없는 회원과 같은 404이다")
    void 상대가_차단() throws Exception {
        block(target, me);

        mockMvc.perform(get("/profile/{id}", target.getId()).cookie(testUsers.cookie(me)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/profile/{id}", 999999L).cookie(testUsers.cookie(me)))
                .andExpect(status().isNotFound());
        assertThat(profile(target, null)).contains("target-글");
    }

    @Test
    @DisplayName("서로 차단했으면 내가 차단한 화면을 보여 준다")
    void 서로_차단() throws Exception {
        block(me, target);
        block(target, me);

        assertBlockedByMe(profile(target, me));
    }

    private void assertBlockedByMe(String html) {
        assertThat(html)
                .contains("ptarget", "class=\"profile-img\"", "id=\"unblockBtn\"")
                .doesNotContain("target-글", "class=\"profile-stats\"", "id=\"followBtn\"", "id=\"messageBtn\"",
                        "id=\"blockBtn\"", "id=\"profilePosts\"", "id=\"reportModal\"");
    }

    private void block(User from, User to) throws Exception {
        mockMvc.perform(put("/api/users/{id}/block", to.getId()).cookie(testUsers.cookie(from)))
                .andExpect(status().isOk());
    }

    private String profile(User owner, User viewer) throws Exception {
        var request = get("/profile/{id}", owner.getId());
        if (viewer != null) {
            request.cookie(testUsers.cookie(viewer));
        }
        return mockMvc.perform(request).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }
}
