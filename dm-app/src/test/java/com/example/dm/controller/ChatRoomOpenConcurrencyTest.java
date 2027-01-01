package com.example.dm.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.dm.entity.ChatRoom;
import com.example.dm.entity.DmMember;
import com.example.dm.repository.ChatRoomRepository;
import com.example.dm.repository.DmMemberRepository;
import com.example.dm.support.TestMembers;
import com.example.messages.support.ConcurrentRequests;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 아직 없는 DM 방을 동시에 열어도 모두 성공하고 방이 하나만 생기는지 확인한다.
 *
 * HTTP로 보내는 이유: open-in-view라 요청 전체가 한 Hibernate 세션을 쓰므로 서비스만 부르면 실제 동작과 다르다.
 * 동시에 커밋돼야 하므로 트랜잭션으로 감싸지 않고, 만든 데이터는 끝나고 직접 지운다.
 * H2와 MySQL은 잠금 동작이 달라 ChatRoomOpenConcurrencyMySqlTest가 같은 테스트를 MySQL에서 한 번 더 돌린다.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ChatRoomOpenConcurrencyTest {

    private static final int THREADS = 8;
    /** 한 번으로는 겹치지 않고 지나갈 수 있어 새 회원으로 반복한다 */
    private static final int ROUNDS = 20;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ChatRoomRepository chatRoomRepository;

    @Autowired
    private DmMemberRepository dmMemberRepository;

    @Autowired
    private TestMembers testMembers;

    private final List<DmMember> members = new ArrayList<>();

    @AfterEach
    void tearDown() {
        chatRoomRepository.deleteAllInBatch();
        dmMemberRepository.deleteAll(members);
    }

    @Test
    @DisplayName("한 사람이 같은 상대의 방을 동시에 여러 번 열어도 모두 같은 방을 받고 방은 하나다")
    void 한_사람이_동시에_열기() throws Exception {
        for (int i = 0; i < ROUNDS; i++) {
            DmMember me = newMember("me" + i);
            DmMember partner = newMember("you" + i);

            Map<String, Long> responses = ConcurrentRequests.send(
                    mockMvc, THREADS, n -> open(me, partner));

            assertOneRoom(me, partner, responses);
        }
    }

    @Test
    @DisplayName("두 사람이 서로의 방을 동시에 열어도 모두 같은 방을 받고 방은 하나다")
    void 서로_동시에_열기() throws Exception {
        for (int i = 0; i < ROUNDS; i++) {
            DmMember me = newMember("me" + i);
            DmMember partner = newMember("you" + i);

            Map<String, Long> responses = ConcurrentRequests.send(
                    mockMvc, THREADS, n -> n % 2 == 0 ? open(me, partner) : open(partner, me));

            assertOneRoom(me, partner, responses);
        }
    }

    /** me를 partner보다 먼저 만들어 id가 작으므로 방의 user1이어야 한다 */
    private void assertOneRoom(DmMember me, DmMember partner, Map<String, Long> responses) {
        List<ChatRoom> rooms = chatRoomRepository.findAllByParticipant(me.getId());
        assertThat(rooms).as("응답 %s", responses)
                .extracting(ChatRoom::getUser1Id, ChatRoom::getUser2Id)
                .containsExactly(tuple(me.getId(), partner.getId()));
        assertThat(responses)
                .isEqualTo(Map.of("200 {\"roomId\":" + rooms.get(0).getId() + "}", (long) THREADS));
    }

    private DmMember newMember(String username) {
        DmMember member = testMembers.create(username);
        members.add(member);
        return member;
    }

    private MockHttpServletRequestBuilder open(DmMember me, DmMember partner) {
        return post("/api/chats/with/{id}", partner.getId()).cookie(testMembers.cookie(me));
    }
}
