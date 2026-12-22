package com.example.notification.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.notification.NotificationApiPaths;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationType;
import com.example.notification.service.NotificationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 본 앱이 부르는 주소의 응답. 받는 사람 것만 보이고 읽음 처리되는지 확인한다 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class InternalNotificationApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private NotificationService notificationService;

    @Test
    @DisplayName("목록은 받는 사람의 알림을 최신순 20개까지 id만 담아 준다")
    void 목록() throws Exception {
        for (long actor = 100; actor < 121; actor++) {
            notificationService.apply(NotificationEvent.created(1L, actor, NotificationType.COMMENT, 10L, actor));
        }
        notificationService.apply(NotificationEvent.created(2L, 100L, NotificationType.FOLLOW, null));

        mockMvc.perform(get(NotificationApiPaths.LIST, 1L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(20))
                .andExpect(jsonPath("$[0].id").isNumber())
                .andExpect(jsonPath("$[0].type").value("COMMENT"))
                .andExpect(jsonPath("$[0].actorId").value(120))
                .andExpect(jsonPath("$[0].postId").value(10))
                .andExpect(jsonPath("$[0].commentId").value(120))
                .andExpect(jsonPath("$[0].createdAt").isString())
                .andExpect(jsonPath("$[0].read").value(false));
    }

    @Test
    @DisplayName("읽음 처리하면 그 사람의 안 읽은 수만 0이 된다")
    void 읽음_처리() throws Exception {
        notificationService.apply(NotificationEvent.created(1L, 3L, NotificationType.FOLLOW, null));
        notificationService.apply(NotificationEvent.created(2L, 3L, NotificationType.FOLLOW, null));

        mockMvc.perform(post(NotificationApiPaths.READ, 1L)).andExpect(status().isOk());

        mockMvc.perform(get(NotificationApiPaths.UNREAD_COUNT, 1L)).andExpect(jsonPath("$.count").value(0));
        mockMvc.perform(get(NotificationApiPaths.UNREAD_COUNT, 2L)).andExpect(jsonPath("$.count").value(1));
    }
}
