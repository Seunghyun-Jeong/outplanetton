package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sns.client.NotificationClient;
import com.example.sns.entity.User;
import com.example.sns.support.TestUsers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 헤더 배지 숫자 테스트.
 *
 * DM과 알림은 다른 앱이 세므로 그 앱이 느리거나 멈춰도 페이지가 영향받지 않게,
 * 페이지를 그리면서 세지 않고 화면이 나중에 묻는다.
 * 헤더가 없는 부분 요청(무한 스크롤 조각)에는 배지가 없다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class HeaderBadgeTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private NotificationClient notificationClient;

    @Autowired
    private TestUsers testUsers;

    @Test
    @DisplayName("페이지를 그릴 때 배지 숫자를 세지 않고 배지를 비워 둔다")
    void 헤더는_배지_숫자를_세지_않는다() throws Exception {
        User me = testUsers.create("me");

        String page = mockMvc.perform(get("/").cookie(testUsers.cookie(me)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String fragment = mockMvc.perform(get("/feed").cookie(testUsers.cookie(me)))
                .andReturn().getResponse().getContentAsString();

        assertThat(page).contains("id=\"chatBadge\"", "id=\"notiBadge\"").doesNotContain("data-count");
        verifyNoInteractions(notificationClient);
        assertThat(fragment).doesNotContain("notiBadge").doesNotContain("chatBadge");
    }
}
