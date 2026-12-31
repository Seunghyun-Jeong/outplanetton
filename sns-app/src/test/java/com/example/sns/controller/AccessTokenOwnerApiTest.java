package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sns.entity.User;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.UserService;
import com.example.sns.support.TestUsers;
import com.example.sns.support.TestWithdrawals;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * 액세스 토큰이 살아 있는 동안 닉네임의 주인이 바뀌어도, 토큰은 발급받은 회원으로만 인증돼야 한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AccessTokenOwnerApiTest {

    @Autowired
    private TestWithdrawals testWithdrawals;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository userRepository;

    @Test
    @DisplayName("닉네임을 바꾼 뒤 다른 사람이 옛 닉네임을 써도 옛 토큰은 원래 회원으로 인증된다")
    void 닉네임_변경_후_옛_토큰() throws Exception {
        User a = testUsers.create("owner1");
        Cookie oldCookie = testUsers.cookie(a);
        userService.updateUsername(a.getId(), "owner1new");
        userRepository.flush();
        User b = testUsers.create("owner1");

        rename(oldCookie, "renamed1").andExpect(status().isOk());

        assertThat(a.getUsername()).isEqualTo("renamed1");
        assertThat(b.getUsername()).isEqualTo("owner1");
    }

    @Test
    @DisplayName("탈퇴한 뒤 다른 사람이 그 닉네임을 써도 옛 토큰은 401이다")
    void 탈퇴_후_옛_토큰() throws Exception {
        User a = testUsers.create("owner2");
        Cookie oldCookie = testUsers.cookie(a);
        testWithdrawals.withdrawAndPurge(a);
        User b = testUsers.create("owner2");

        rename(oldCookie, "renamed2").andExpect(status().isUnauthorized());

        assertThat(b.getUsername()).isEqualTo("owner2");
    }

    @Test
    @DisplayName("정지된 회원의 옛 토큰은 다른 사람이 옛 닉네임을 써도 403이다")
    void 정지_후_옛_토큰() throws Exception {
        User a = testUsers.create("owner3");
        Cookie oldCookie = testUsers.cookie(a);
        userService.updateUsername(a.getId(), "owner3new");
        userService.suspendUser(a.getId(), "1d");
        userRepository.flush();
        User b = testUsers.create("owner3");

        rename(oldCookie, "renamed3").andExpect(status().isForbidden());

        assertThat(a.getUsername()).isEqualTo("owner3new");
        assertThat(b.getUsername()).isEqualTo("owner3");
    }

    private ResultActions rename(Cookie cookie, String newUsername) throws Exception {
        return mockMvc.perform(put("/api/users/username")
                .cookie(cookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + newUsername + "\"}"));
    }
}
