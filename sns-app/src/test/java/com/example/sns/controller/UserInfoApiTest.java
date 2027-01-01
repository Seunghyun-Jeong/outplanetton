package com.example.sns.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sns.entity.User;
import com.example.sns.support.TestUsers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** React 화면이 읽는 내 정보와 가입 규칙 API */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class UserInfoApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestUsers testUsers;

    @Test
    @DisplayName("내 정보는 로그인한 회원의 id, 닉네임, 권한과 탈퇴 유예 일수만 준다")
    void 내_정보() throws Exception {
        User user = testUsers.create("viewer");

        mockMvc.perform(get("/api/users/me").cookie(testUsers.cookie(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.*", org.hamcrest.Matchers.hasSize(4)))
                .andExpect(jsonPath("$.id").value(user.getId()))
                .andExpect(jsonPath("$.username").value("viewer"))
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.withdrawalGraceDays").value(User.WITHDRAWAL_GRACE_PERIOD.toDays()));
    }

    @Test
    @DisplayName("비로그인의 내 정보 요청은 401이다")
    void 비로그인_내_정보() throws Exception {
        mockMvc.perform(get("/api/users/me"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("가입 규칙은 비로그인도 받고 값과 안내 문구가 가입 검증의 상수와 같다")
    void 가입_규칙() throws Exception {
        mockMvc.perform(get("/api/users/signup-rules"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username.min").value(4))
                .andExpect(jsonPath("$.username.max").value(10))
                .andExpect(jsonPath("$.username.regex")
                        .value(com.example.sns.dto.UserSignUpRequest.USERNAME_REGEX))
                .andExpect(jsonPath("$.username.hint")
                        .value(com.example.sns.dto.UserSignUpRequest.USERNAME_HINT))
                .andExpect(jsonPath("$.username.lengthMessage")
                        .value(com.example.sns.dto.UserSignUpRequest.USERNAME_LENGTH_MESSAGE))
                .andExpect(jsonPath("$.username.patternMessage")
                        .value(com.example.sns.dto.UserSignUpRequest.USERNAME_CHARACTER_MESSAGE))
                .andExpect(jsonPath("$.passwordConditions.length()").value(5))
                .andExpect(jsonPath("$.passwordConditions[0].label").value("8~15자"))
                .andExpect(jsonPath("$.passwordConditions[0].regex").value("^.{8,15}$"));
    }
}
