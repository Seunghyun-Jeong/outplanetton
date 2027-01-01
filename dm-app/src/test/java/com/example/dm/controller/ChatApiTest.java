package com.example.dm.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.logging.LogCapture;
import com.example.messages.member.MemberEvent;
import com.example.dm.entity.DmMember;
import com.example.dm.repository.DmMemberRepository;
import com.example.dm.service.DmMemberService;
import com.example.dm.support.TestMembers;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * 채팅 API 테스트.
 * 로그인 상태는 실제 로그인처럼 JWT 쿠키를 실어서 만든다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ChatApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestMembers testMembers;

    @Autowired
    private DmMemberService dmMemberService;

    @Autowired
    private DmMemberRepository dmMemberRepository;

    private DmMember me;
    private DmMember other;
    private Cookie myCookie;
    private Cookie otherCookie;

    @BeforeEach
    void setUp() {
        me = testMembers.create("tester1");
        other = testMembers.create("tester2");
        myCookie = testMembers.cookie(me);
        otherCookie = testMembers.cookie(other);
    }

    private Long openRoom() throws Exception {
        String body = mockMvc.perform(post("/api/chats/with/{id}", other.getId()).cookie(myCookie))
                .andReturn().getResponse().getContentAsString();
        return Long.valueOf(body.replaceAll("\\D", ""));
    }

    private void send(Long roomId, Cookie cookie, String content) throws Exception {
        mockMvc.perform(post("/api/chats/{roomId}/messages", roomId)
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"" + content + "\"}"))
                .andExpect(status().isOk());
    }

    /** 방의 최신 메시지 id (목록이 최신순이라 첫 번째) */
    private Long lastMessageId(Long roomId) throws Exception {
        String body = mockMvc.perform(get("/api/chats/{roomId}/messages", roomId).cookie(myCookie))
                .andReturn().getResponse().getContentAsString();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"id\":(\\d+)").matcher(body);
        m.find();
        return Long.valueOf(m.group(1));
    }

    @Test
    @DisplayName("DM을 보내고 읽어도 로그에 메시지 내용이 없다")
    void 로그에_메시지_내용이_없다() throws Exception {
        Long roomId = openRoom();

        try (LogCapture logs = LogCapture.capture()) {
            send(roomId, myCookie, "secret-dm-content");
            mockMvc.perform(get("/api/chats/{roomId}/messages", roomId).cookie(otherCookie))
                    .andExpect(status().isOk());

            assertThat(logs.containing("secret-dm-content")).isEmpty();
        }
    }

    @Test
    @DisplayName("이전 메시지는 받은 묶음의 가장 오래된 메시지를 넘겨 이어서 받는다")
    void 이전_메시지를_이어서_받는다() throws Exception {
        Long roomId = openRoom();
        for (int i = 0; i < 31; i++) {
            send(roomId, myCookie, "m" + i);
        }

        String latest = mockMvc.perform(get("/api/chats/{roomId}/messages", roomId).cookie(myCookie))
                .andExpect(jsonPath("$.messages.length()").value(30))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andReturn().getResponse().getContentAsString();

        // 화면이 하는 그대로, 응답에서 가장 오래된 메시지(마지막)의 값을 넘긴다
        mockMvc.perform(get("/api/chats/{roomId}/messages", roomId)
                        .param("beforeAt", JsonPath.<String>read(latest, "$.messages[29].createdAt"))
                        .param("beforeId", String.valueOf(JsonPath.<Integer>read(latest, "$.messages[29].id")))
                        .cookie(myCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(1))
                .andExpect(jsonPath("$.messages[0].content").value("m0"))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @DisplayName("로그인하지 않으면 채팅을 쓸 수 없다")
    void 비로그인은_401() throws Exception {
        mockMvc.perform(get("/api/chats"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("같은 상대와 방을 두 번 열어도 방은 하나다")
    void 방은_하나만_생긴다() throws Exception {
        Long first = openRoom();

        // 상대 쪽에서 열어도 같은 방이어야 한다
        mockMvc.perform(post("/api/chats/with/{id}", me.getId()).cookie(otherCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roomId").value(first));
    }

    @Test
    @DisplayName("자기 자신과는 방을 열 수 없다")
    void 자기자신은_400() throws Exception {
        mockMvc.perform(post("/api/chats/with/{id}", me.getId()).cookie(myCookie))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("자기 자신과는 대화할 수 없습니다."));
    }

    @Test
    @DisplayName("메시지를 보내면 상대의 메시지 목록에 보인다")
    void 메시지_전송과_조회() throws Exception {
        Long roomId = openRoom();
        send(roomId, myCookie, "안녕하세요");

        mockMvc.perform(get("/api/chats/{roomId}/messages", roomId).cookie(otherCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[0].content").value("안녕하세요"))
                .andExpect(jsonPath("$.messages[0].senderId").value(me.getId()));
    }

    @Test
    @DisplayName("참여자가 아닌 사람은 방의 메시지를 볼 수 없다")
    void 남의_방은_403() throws Exception {
        Long roomId = openRoom();
        DmMember stranger = testMembers.create("tester3");

        mockMvc.perform(get("/api/chats/{roomId}/messages", roomId).cookie(testMembers.cookie(stranger)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("참여 중인 채팅방이 아닙니다."));
    }

    @Test
    @DisplayName("방의 상대 정보는 보는 사람 기준으로 준다")
    void 상대_정보() throws Exception {
        Long roomId = openRoom();

        mockMvc.perform(get("/api/chats/{roomId}", roomId).cookie(myCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.partnerId").value(other.getId()))
                .andExpect(jsonPath("$.partnerUsername").value("tester2"))
                .andExpect(jsonPath("$.partnerProfileImageUrl").value(nullValue()))
                .andExpect(jsonPath("$.maxMessageLength").value(1000));
        mockMvc.perform(get("/api/chats/{roomId}", roomId).cookie(otherCookie))
                .andExpect(jsonPath("$.partnerId").value(me.getId()))
                .andExpect(jsonPath("$.partnerUsername").value("tester1"));
    }

    @Test
    @DisplayName("상대 정보는 참여자가 아니면 403, 없는 방은 404, 비로그인은 401")
    void 상대_정보_접근_제한() throws Exception {
        Long roomId = openRoom();
        DmMember stranger = testMembers.create("tester3");

        mockMvc.perform(get("/api/chats/{roomId}", roomId).cookie(testMembers.cookie(stranger)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("참여 중인 채팅방이 아닙니다."));
        mockMvc.perform(get("/api/chats/{roomId}", roomId + 1000).cookie(myCookie))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("채팅방을 찾을 수 없습니다."));
        mockMvc.perform(get("/api/chats/{roomId}", roomId))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("상대가 보낸 메시지만큼 안읽음 수가 오르고, 읽음 처리하면 0이 된다")
    void 안읽음_수와_읽음_처리() throws Exception {
        Long roomId = openRoom();
        send(roomId, myCookie, "하나");
        send(roomId, myCookie, "둘");

        mockMvc.perform(get("/api/chats/unread-count").cookie(otherCookie))
                .andExpect(jsonPath("$.count").value(2));

        // 내가 보낸 메시지는 나의 안읽음에 포함되지 않는다
        mockMvc.perform(get("/api/chats/unread-count").cookie(myCookie))
                .andExpect(jsonPath("$.count").value(0));

        mockMvc.perform(post("/api/chats/{roomId}/read", roomId).cookie(otherCookie))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/chats/unread-count").cookie(otherCookie))
                .andExpect(jsonPath("$.count").value(0));
    }

    @Test
    @DisplayName("상대가 읽으면 내 메시지에 읽음 표시가 붙는다")
    void 읽음_표시() throws Exception {
        Long roomId = openRoom();
        send(roomId, myCookie, "읽었니");

        // 상대가 읽기 전에는 읽음 표시가 없다
        mockMvc.perform(get("/api/chats/{roomId}/messages", roomId).cookie(myCookie))
                .andExpect(jsonPath("$.messages[0].read").value(false));

        mockMvc.perform(post("/api/chats/{roomId}/read", roomId).cookie(otherCookie))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/chats/{roomId}/messages", roomId).cookie(myCookie))
                .andExpect(jsonPath("$.messages[0].read").value(true));
    }

    @Test
    @DisplayName("상대가 읽기 전이면 내 메시지를 수정할 수 있고 수정됨으로 표시된다")
    void 메시지_수정() throws Exception {
        Long roomId = openRoom();
        send(roomId, myCookie, "오타가 있는 메시지");
        Long messageId = lastMessageId(roomId);

        mockMvc.perform(put("/api/chats/messages/{id}", messageId)
                        .cookie(myCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"고친 메시지\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("고친 메시지"))
                .andExpect(jsonPath("$.edited").value(true));
    }

    @Test
    @DisplayName("삭제하면 내용은 비워지고 삭제 표시만 남는다")
    void 메시지_삭제() throws Exception {
        Long roomId = openRoom();
        send(roomId, myCookie, "지울 메시지");
        Long messageId = lastMessageId(roomId);

        mockMvc.perform(delete("/api/chats/messages/{id}", messageId).cookie(myCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(true))
                .andExpect(jsonPath("$.content").value(""));
    }

    @Test
    @DisplayName("상대가 읽은 뒤에는 수정도 삭제도 할 수 없다")
    void 읽은_뒤에는_수정_삭제_불가() throws Exception {
        Long roomId = openRoom();
        send(roomId, myCookie, "이미 읽힌 메시지");
        Long messageId = lastMessageId(roomId);

        mockMvc.perform(post("/api/chats/{roomId}/read", roomId).cookie(otherCookie));

        mockMvc.perform(put("/api/chats/messages/{id}", messageId)
                        .cookie(myCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"바꿔보기\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("상대가 읽은 메시지는 수정하거나 삭제할 수 없습니다."));

        mockMvc.perform(delete("/api/chats/messages/{id}", messageId).cookie(myCookie))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("남이 보낸 메시지는 수정할 수 없다")
    void 남의_메시지는_수정_불가() throws Exception {
        Long roomId = openRoom();
        send(roomId, myCookie, "내 메시지");
        Long messageId = lastMessageId(roomId);

        mockMvc.perform(put("/api/chats/messages/{id}", messageId)
                        .cookie(otherCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"가로채기\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("본인이 보낸 메시지만 수정하거나 삭제할 수 있습니다."));
    }

    @Test
    @DisplayName("이미 삭제한 메시지는 다시 수정할 수 없다")
    void 삭제된_메시지는_수정_불가() throws Exception {
        Long roomId = openRoom();
        send(roomId, myCookie, "지울 메시지");
        Long messageId = lastMessageId(roomId);

        mockMvc.perform(delete("/api/chats/messages/{id}", messageId).cookie(myCookie));

        mockMvc.perform(put("/api/chats/messages/{id}", messageId)
                        .cookie(myCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"되살리기\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("이미 삭제된 메시지입니다."));
    }

    @Test
    @DisplayName("방 목록에 마지막 메시지와 안읽음 수가 함께 나온다")
    void 방_목록() throws Exception {
        Long roomId = openRoom();
        send(roomId, myCookie, "첫 메시지");
        send(roomId, myCookie, "마지막 메시지");

        mockMvc.perform(get("/api/chats").cookie(otherCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rooms[0].partnerUsername").value("tester1"))
                .andExpect(jsonPath("$.rooms[0].lastMessage").value("마지막 메시지"))
                .andExpect(jsonPath("$.rooms[0].unreadCount").value(2));
    }

    @Test
    @DisplayName("상대가 탈퇴 유예 중이면 없는 상대처럼 숨기고 404이며, 취소하면 방과 메시지와 안읽음 수가 그대로 돌아온다")
    void 탈퇴_유예_중인_상대() throws Exception {
        Long roomId = openRoom();
        send(roomId, otherCookie, "남는 메시지");
        send(roomId, myCookie, "내 메시지");
        Long mine = lastMessageId(roomId);
        String text = "{\"content\":\"x\"}";

        dmMemberService.apply(MemberEvent.of(other.getId(), 1, "tester2", null, null, 1, true));

        mockMvc.perform(get("/api/chats").cookie(myCookie)).andExpect(jsonPath("$.rooms").isEmpty());
        mockMvc.perform(get("/api/chats/unread-count").cookie(myCookie)).andExpect(jsonPath("$.count").value(0));
        for (MockHttpServletRequestBuilder request : List.of(
                post("/api/chats/with/{id}", other.getId()),
                get("/api/chats/{roomId}", roomId),
                get("/api/chats/{roomId}/messages", roomId),
                post("/api/chats/{roomId}/read", roomId),
                post("/api/chats/{roomId}/messages", roomId).contentType(MediaType.APPLICATION_JSON).content(text),
                put("/api/chats/messages/{id}", mine).contentType(MediaType.APPLICATION_JSON).content(text),
                delete("/api/chats/messages/{id}", mine))) {
            mockMvc.perform(request.cookie(myCookie)).andExpect(status().isNotFound());
        }

        dmMemberService.apply(MemberEvent.of(other.getId(), 2, "tester2", null, null, 1, false));

        mockMvc.perform(get("/api/chats").cookie(myCookie))
                .andExpect(jsonPath("$.rooms[0].partnerUsername").value("tester2"))
                .andExpect(jsonPath("$.rooms[0].lastMessage").value("내 메시지"))
                .andExpect(jsonPath("$.rooms[0].unreadCount").value(1));
        mockMvc.perform(get("/api/chats/unread-count").cookie(myCookie)).andExpect(jsonPath("$.count").value(1));
        mockMvc.perform(get("/api/chats/{roomId}/messages", roomId).cookie(myCookie))
                .andExpect(jsonPath("$.messages.length()").value(2));
    }

    @Test
    @DisplayName("상대의 이름과 사진은 회원 테이블이 아니라 사본의 값이다")
    void 사본의_값을_쓴다() throws Exception {
        Long roomId = openRoom();
        dmMemberService.apply(MemberEvent.of(other.getId(), 1, "copied", "/uploads/copy.png", null, 0, false));

        mockMvc.perform(get("/api/chats/{roomId}", roomId).cookie(myCookie))
                .andExpect(jsonPath("$.partnerUsername").value("copied"))
                .andExpect(jsonPath("$.partnerProfileImageUrl").value("http://img.test/uploads/copy.png"));
        mockMvc.perform(get("/api/chats").cookie(myCookie))
                .andExpect(jsonPath("$.rooms[0].partnerUsername").value("copied"))
                .andExpect(jsonPath("$.rooms[0].partnerProfileImageUrl").value("http://img.test/uploads/copy.png"));
        // 사본에는 호스트를 붙이지 않는다. 사진 호스트가 바뀌어도 DB를 고치지 않는다
        assertThat(dmMemberRepository.findById(other.getId()).orElseThrow().getProfileImageUrl())
                .isEqualTo("/uploads/copy.png");
    }

    @Test
    @DisplayName("사본이 아직 없는 상대와는 방을 열 수 없고 잠시 후 다시 시도하라고 안내한다")
    void 사본이_없으면_404() throws Exception {
        mockMvc.perform(post("/api/chats/with/{id}", other.getId() + 1000).cookie(myCookie))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("유저를 찾을 수 없습니다. 방금 가입한 유저라면 잠시 후 다시 시도해 주세요."));
    }
}
