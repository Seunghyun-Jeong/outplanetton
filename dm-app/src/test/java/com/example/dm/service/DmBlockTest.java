package com.example.dm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.example.dm.entity.DmMember;
import com.example.dm.support.TestMembers;
import com.example.messages.block.BlockEvent;
import com.example.messages.member.MemberEvent;
import com.example.messages.push.PushPublisher;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/** 차단 이벤트를 DM 차단 사본에 반영하는 규칙과, 그 사본으로 막는 API */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class DmBlockTest {

    private static final String SEND_DENIED = "메시지를 보낼 수 없는 상대입니다.";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestMembers testMembers;

    @Autowired
    private DmBlockService dmBlockService;

    @Autowired
    private DmMemberService dmMemberService;

    @Autowired
    private EntityManager entityManager;

    @MockitoBean
    private PushPublisher pushPublisher;

    private DmMember me;
    private DmMember other;
    private long roomId;

    @BeforeEach
    void setUp() throws Exception {
        me = testMembers.create("blocker");
        other = testMembers.create("blockee");
        roomId = roomIdOf(openRoom(me, other.getId()));
    }

    @Test
    @DisplayName("당한 쪽이 보낸 메시지는 본인에게만 남고, 차단한 쪽의 대화, 미리보기, 시각, 안 읽은 수와 푸시에는 없다")
    void 당한_쪽의_전송() throws Exception {
        send(other, "차단 전");
        read(me);
        apply(BlockEvent.block(me.getId(), other.getId(), 1));
        String before = json(me, "/api/chats", "$.rooms[0].lastMessageAt");
        clearInvocations(pushPublisher);

        for (int i = 0; i < 35; i++) {
            MockHttpServletResponse sent = send(other, "차단 중 " + i);
            assertThat(sent.getStatus()).isEqualTo(200);
            assertThat(JsonPath.<Boolean>read(sent.getContentAsString(), "$.read")).isFalse();
        }
        verifyNoInteractions(pushPublisher);

        assertThat(contents(other)).hasSize(30).contains("차단 중 34");
        assertThat(this.<List<Boolean>>json(other, messagesUrl(), "$.messages[*].read")).containsOnly(false);
        assertThat(this.<String>json(other, "/api/chats", "$.rooms[0].lastMessage")).isEqualTo("차단 중 34");
        assertThat(this.<String>json(other, "/api/chats", "$.rooms[0].lastMessageAt"))
                .isEqualTo(this.<String>json(other, messagesUrl(), "$.messages[0].createdAt"));

        for (boolean unblocked : new boolean[]{false, true}) {
            if (unblocked) {
                apply(BlockEvent.unblock(me.getId(), other.getId(), 2));
            }
            assertThat(contents(me)).containsExactly("차단 전");
            assertThat(this.<String>json(me, "/api/chats", "$.rooms[0].lastMessage")).isEqualTo("차단 전");
            assertThat(this.<String>json(me, "/api/chats", "$.rooms[0].lastMessageAt")).isEqualTo(before);
            assertThat(this.<Integer>json(me, "/api/chats", "$.rooms[0].unreadCount")).isZero();
            assertThat(this.<Integer>json(me, "/api/chats/unread-count", "$.count")).isZero();
        }
    }

    @Test
    @DisplayName("이전 메시지를 더 불러와도 막힌 메시지는 없다")
    void 이전_메시지() throws Exception {
        send(other, "옛 메시지");
        apply(BlockEvent.block(me.getId(), other.getId(), 1));
        send(other, "막힌 메시지");
        apply(BlockEvent.unblock(me.getId(), other.getId(), 2));
        String newest = send(me, "새 메시지").getContentAsString();
        String url = messagesUrl() + "?beforeAt=" + JsonPath.<String>read(newest, "$.createdAt")
                + "&beforeId=" + JsonPath.<Integer>read(newest, "$.id");

        assertThat(this.<List<String>>json(me, url, "$.messages[*].content")).containsExactly("옛 메시지");
        assertThat(this.<List<String>>json(other, url, "$.messages[*].content"))
                .containsExactly("막힌 메시지", "옛 메시지");
    }

    @Test
    @DisplayName("막힌 메시지는 차단한 쪽의 방 순서를 바꾸지 않는다")
    void 방_순서() throws Exception {
        DmMember third = testMembers.create("third");
        long thirdRoom = roomIdOf(openRoom(third, me.getId()));
        send(other, "먼저");
        call(third, post("/api/chats/{id}/messages", thirdRoom)
                .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"나중\"}"));
        apply(BlockEvent.block(me.getId(), other.getId(), 1));
        send(other, "막힌 메시지");

        assertThat(this.<List<Integer>>json(me, "/api/chats", "$.rooms[*].roomId"))
                .containsExactly((int) thirdRoom, (int) roomId);
        assertThat(this.<List<Integer>>json(other, "/api/chats", "$.rooms[*].roomId")).containsExactly((int) roomId);
    }

    @Test
    @DisplayName("차단한 쪽의 전송과 수정은 403이고, 방 열기 응답은 없는 회원과 같다")
    void 차단한_쪽() throws Exception {
        long myMessage = messageId(send(me));
        apply(BlockEvent.block(me.getId(), other.getId(), 1));

        assertDenied(send(me));
        assertDenied(edit(me, myMessage));
        MockHttpServletResponse blocked = openRoom(me, other.getId());
        MockHttpServletResponse absent = openRoom(me, 999_999L);
        assertThat(blocked.getStatus()).isEqualTo(404).isEqualTo(absent.getStatus());
        assertThat(blocked.getContentAsString()).isEqualTo(absent.getContentAsString());
    }

    @Test
    @DisplayName("상대가 정지 상태면 정지 안내가 먼저고, 내가 한 차단은 그보다 먼저다")
    void 정지와의_순서() throws Exception {
        apply(BlockEvent.block(me.getId(), other.getId(), 1));
        LocalDateTime until = LocalDateTime.now().plusDays(1);
        dmMemberService.apply(MemberEvent.of(me.getId(), 1, "blocker", null, until, 0, false));

        assertThat(send(other).getStatus()).isEqualTo(400);
        assertThat(openRoom(other, me.getId()).getStatus()).isEqualTo(400);

        dmMemberService.apply(MemberEvent.of(me.getId(), 2, "blocker", null, null, 0, false));
        dmMemberService.apply(MemberEvent.of(other.getId(), 1, "blockee", null, until, 0, false));
        assertDenied(send(me));
    }

    @Test
    @DisplayName("당한 쪽은 전달되지 않은 메시지를 푸시 없이 수정, 삭제할 수 있고 해제 뒤에도 같다")
    void 전달되지_않은_메시지의_수정_삭제() throws Exception {
        apply(BlockEvent.block(me.getId(), other.getId(), 1));
        long first = messageId(send(other));
        long second = messageId(send(other));
        clearInvocations(pushPublisher);

        assertThat(edit(other, first).getStatus()).isEqualTo(200);
        assertThat(call(other, delete("/api/chats/messages/{id}", first)).getStatus()).isEqualTo(200);
        apply(BlockEvent.unblock(me.getId(), other.getId(), 2));
        assertThat(edit(other, second).getStatus()).isEqualTo(200);
        assertThat(call(other, delete("/api/chats/messages/{id}", second)).getStatus()).isEqualTo(200);

        verifyNoInteractions(pushPublisher);
        assertThat(contents(me)).isEmpty();
    }

    @Test
    @DisplayName("차단 전에 전달된 안 읽힌 메시지는 읽힌 메시지와 같은 응답으로 수정을 막고 삭제는 된다")
    void 전달된_메시지의_수정_삭제() throws Exception {
        long message = messageId(send(other));
        apply(BlockEvent.block(me.getId(), other.getId(), 1));

        MockHttpServletResponse response = edit(other, message);

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(JsonPath.<String>read(response.getContentAsString(), "$.message"))
                .isEqualTo("상대가 읽은 메시지는 수정하거나 삭제할 수 없습니다.");
        assertThat(call(other, delete("/api/chats/messages/{id}", message)).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("차단 중에 읽으면 내 안 읽은 수만 줄고, 보낸 사람에게는 해제 뒤에도 읽음으로 보이지 않는다")
    void 차단_중_읽음() throws Exception {
        send(other, "차단 전");
        apply(BlockEvent.block(me.getId(), other.getId(), 1));
        clearInvocations(pushPublisher);

        read(me);

        assertThat(this.<Integer>json(me, "/api/chats/unread-count", "$.count")).isZero();
        verify(pushPublisher, never()).content(eq(other.getId()), any());
        assertThat(this.<List<Boolean>>json(other, messagesUrl(), "$.messages[*].read")).containsExactly(false);

        apply(BlockEvent.unblock(me.getId(), other.getId(), 2));
        long delivered = messageId(send(other, "해제 뒤"));
        read(me);

        // 화면이 읽음 표시를 켜는 대상은 이번에 읽은 메시지뿐이다
        verify(pushPublisher).content(other.getId(),
                Map.of("type", "chat-read", "roomId", roomId, "messageIds", List.of(delivered)));
        assertThat(this.<List<Boolean>>json(other, messagesUrl(), "$.messages[*].read"))
                .containsExactly(true, false);
    }

    @Test
    @DisplayName("당한 쪽은 방을 열 수 있고, 새로 만든 방은 차단한 쪽 목록에 메시지를 보내도 나오지 않는다")
    void 당한_쪽의_방_열기() throws Exception {
        DmMember third = testMembers.create("third");
        apply(BlockEvent.block(me.getId(), third.getId(), 1));

        MockHttpServletResponse opened = openRoom(third, me.getId());
        assertThat(opened.getStatus()).isEqualTo(200);
        long newRoom = roomIdOf(opened);
        assertThat(this.<List<Integer>>json(me, "/api/chats", "$.rooms[*].roomId")).containsExactly((int) roomId);

        call(third, post("/api/chats/{id}/messages", newRoom)
                .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"안녕\"}"));
        assertThat(this.<List<Integer>>json(me, "/api/chats", "$.rooms[*].roomId")).containsExactly((int) roomId);
        assertThat(this.<List<Integer>>json(third, "/api/chats", "$.rooms[*].roomId")).containsExactly((int) newRoom);
        assertThat(roomIdOf(openRoom(third, me.getId()))).isEqualTo(newRoom);

        apply(BlockEvent.unblock(me.getId(), third.getId(), 2));
        assertThat(this.<List<Integer>>json(me, "/api/chats", "$.rooms[*].roomId")).containsExactly((int) roomId);
    }

    @Test
    @DisplayName("나를 차단한 상대의 사진은 목록과 대화방 상단에서 null이고, 서로 차단해도 같다")
    void 상대_사진() throws Exception {
        dmMemberService.apply(MemberEvent.of(me.getId(), 1, "blocker", "/uploads/me.jpg", null, 0, false));
        dmMemberService.apply(MemberEvent.of(other.getId(), 1, "blockee", "/uploads/other.jpg", null, 0, false));
        send(me);
        apply(BlockEvent.block(me.getId(), other.getId(), 1));

        assertThat(this.<String>json(other, "/api/chats", "$.rooms[0].partnerProfileImageUrl")).isNull();
        assertThat(this.<String>json(other, "/api/chats/" + roomId, "$.partnerProfileImageUrl")).isNull();
        assertThat(this.<String>json(other, "/api/chats", "$.rooms[0].partnerUsername")).isEqualTo("blocker");
        assertThat(this.<String>json(me, "/api/chats", "$.rooms[0].partnerProfileImageUrl")).endsWith("other.jpg");

        apply(BlockEvent.block(other.getId(), me.getId(), 1));
        assertThat(this.<String>json(me, "/api/chats", "$.rooms[0].partnerProfileImageUrl")).isNull();
        assertThat(this.<String>json(me, "/api/chats/" + roomId, "$.partnerProfileImageUrl")).isNull();
        assertThat(this.<String>json(other, "/api/chats/" + roomId, "$.partnerProfileImageUrl")).isNull();
    }

    @Test
    @DisplayName("차단해도 삭제, 조회, 읽음 처리, 방 목록, 상대 정보는 된다")
    void 차단해도_되는_것() throws Exception {
        long myMessage = messageId(send(me));
        apply(BlockEvent.block(me.getId(), other.getId(), 1));

        assertThat(call(me, delete("/api/chats/messages/{id}", myMessage)).getStatus()).isEqualTo(200);
        assertThat(call(other, get("/api/chats/{id}/messages", roomId)).getStatus()).isEqualTo(200);
        assertThat(call(other, post("/api/chats/{id}/read", roomId)).getStatus()).isEqualTo(200);
        assertThat(call(other, get("/api/chats/{id}", roomId)).getStatus()).isEqualTo(200);
        assertThat(this.<Integer>json(other, "/api/chats", "$.rooms.length()")).isEqualTo(1);
    }

    @Test
    @DisplayName("해제하면 다시 되고, 해제 뒤에 늦게 온 차단 이벤트는 무시한다")
    void 해제와_늦게_온_차단() throws Exception {
        BlockEvent block = BlockEvent.block(me.getId(), other.getId(), 1);
        apply(block);
        apply(BlockEvent.unblock(me.getId(), other.getId(), 2));

        assertThat(send(me).getStatus()).isEqualTo(200);
        assertThat(send(other).getStatus()).isEqualTo(200);
        assertThat(openRoom(other, me.getId()).getStatus()).isEqualTo(200);

        assertThat(apply(block)).isFalse();
        assertThat(send(me).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("해제가 차단보다 먼저 와도 늦게 온 차단은 무시한다")
    void 해제가_먼저_온_경우() throws Exception {
        apply(BlockEvent.unblock(me.getId(), other.getId(), 2));
        apply(BlockEvent.block(me.getId(), other.getId(), 1));

        assertThat(send(me).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("같은 이벤트가 두 번 와도 결과가 같다")
    void 중복() throws Exception {
        BlockEvent block = BlockEvent.block(me.getId(), other.getId(), 1);
        assertThat(apply(block)).isTrue();
        assertThat(apply(block)).isFalse();
        assertDenied(send(me));

        BlockEvent unblock = BlockEvent.unblock(me.getId(), other.getId(), 2);
        assertThat(apply(unblock)).isTrue();
        assertThat(apply(unblock)).isFalse();
        assertThat(send(me).getStatus()).isEqualTo(200);
        assertThat(rows()).isEqualTo(1);
    }

    @Test
    @DisplayName("서로 차단한 뒤 한쪽만 해제하면 남은 방향의 규칙을 따른다")
    void 서로_차단() throws Exception {
        apply(BlockEvent.block(me.getId(), other.getId(), 1));
        apply(BlockEvent.block(other.getId(), me.getId(), 1));
        apply(BlockEvent.unblock(me.getId(), other.getId(), 2));

        assertThat(send(me, "막힌 메시지").getStatus()).isEqualTo(200);
        assertThat(contents(other)).isEmpty();
        assertDenied(send(other));
    }

    @Test
    @DisplayName("탈퇴하면 양방향 사본을 지우고, 탈퇴 뒤에 온 차단 이벤트는 사본을 만들지 않는다")
    void 탈퇴() {
        DmMember third = testMembers.create("third");
        apply(BlockEvent.block(me.getId(), other.getId(), 1));
        apply(BlockEvent.block(other.getId(), me.getId(), 1));
        apply(BlockEvent.block(me.getId(), third.getId(), 2));

        dmMemberService.apply(MemberEvent.withdrawn(other.getId(), 3));
        assertThat(rows()).isEqualTo(1);

        assertThat(apply(BlockEvent.block(me.getId(), other.getId(), 4))).isFalse();
        assertThat(apply(BlockEvent.block(other.getId(), me.getId(), 4))).isFalse();
        assertThat(rows()).isEqualTo(1);
    }

    @Test
    @DisplayName("회원 사본보다 먼저 온 차단 이벤트도 반영한다")
    void 회원_사본보다_먼저() {
        assertThat(apply(BlockEvent.block(me.getId(), 888_888L, 1))).isTrue();

        assertThat(dmBlockService.isBlocking(me.getId(), 888_888L)).isTrue();
    }

    private boolean apply(BlockEvent event) {
        return dmBlockService.apply(event);
    }

    private long rows() {
        return (Long) entityManager.createQuery("SELECT COUNT(b) FROM DmBlock b").getSingleResult();
    }

    private void assertDenied(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(JsonPath.<String>read(response.getContentAsString(), "$.message")).isEqualTo(SEND_DENIED);
    }

    private MockHttpServletResponse openRoom(DmMember from, Long partnerId) throws Exception {
        return call(from, post("/api/chats/with/{id}", partnerId));
    }

    private void read(DmMember from) throws Exception {
        assertThat(call(from, post("/api/chats/{id}/read", roomId)).getStatus()).isEqualTo(200);
    }

    private String messagesUrl() {
        return "/api/chats/" + roomId + "/messages";
    }

    private List<String> contents(DmMember viewer) throws Exception {
        return json(viewer, messagesUrl(), "$.messages[*].content");
    }

    private <T> T json(DmMember viewer, String url, String path) throws Exception {
        return JsonPath.read(call(viewer, get(url)).getContentAsString(), path);
    }

    private long roomIdOf(MockHttpServletResponse response) throws Exception {
        return ((Number) JsonPath.read(response.getContentAsString(), "$.roomId")).longValue();
    }

    private MockHttpServletResponse send(DmMember from) throws Exception {
        return send(from, "안녕");
    }

    private MockHttpServletResponse send(DmMember from, String content) throws Exception {
        return call(from, post("/api/chats/{id}/messages", roomId)
                .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"" + content + "\"}"));
    }

    private MockHttpServletResponse edit(DmMember from, long messageId) throws Exception {
        return call(from, put("/api/chats/messages/{id}", messageId)
                .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"고침\"}"));
    }

    private long messageId(MockHttpServletResponse response) throws Exception {
        return ((Number) JsonPath.read(response.getContentAsString(), "$.id")).longValue();
    }

    private MockHttpServletResponse call(DmMember from, MockHttpServletRequestBuilder request) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(request.cookie(testMembers.cookie(from)))
                .andReturn().getResponse();
        response.setCharacterEncoding("UTF-8");
        return response;
    }
}
