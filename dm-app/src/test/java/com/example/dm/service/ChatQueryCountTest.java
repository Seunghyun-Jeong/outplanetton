package com.example.dm.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.messages.block.BlockEvent;
import com.example.messages.member.MemberEvent;
import com.example.dm.dto.ChatRoomDto;
import com.example.dm.entity.ChatRoom;
import com.example.dm.entity.DmMember;
import com.example.dm.repository.ChatMessageRepository;
import com.example.dm.repository.ChatRoomRepository;
import com.example.dm.support.TestMembers;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/**
 * 방 목록과 회원 탈퇴 이벤트 반영의 DM 쿼리 테스트.
 *
 * 채팅 엔티티는 회원을 id로만 가져서, 상대 정보를 방마다 읽거나 메시지를 한 건씩 지우면
 * 방과 메시지 수만큼 쿼리가 늘어난다. 대상이 적을 때와 많을 때 쿼리 수가 같은지로 확인한다.
 */
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=WARN"
})
@Transactional
class ChatQueryCountTest {

    @Autowired
    private ChatService chatService;

    @Autowired
    private DmMemberService dmMemberService;

    @Autowired
    private DmBlockService dmBlockService;

    @Autowired
    private ChatRoomRepository chatRoomRepository;

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private TestMembers testMembers;

    @Test
    @DisplayName("방 목록은 방이 늘어도 쿼리 수가 같다")
    void 방이_늘어도_쿼리_수가_같다() {
        long few = countRoomListQueries("a", 2);
        long many = countRoomListQueries("b", 15);

        assertThat(many)
                .as("방 2개일 때 %d회, 15개일 때 %d회", few, many)
                .isEqualTo(few);
    }

    @Test
    @DisplayName("전달되지 않은 메시지가 있는 방이 늘어도 목록 쿼리 수가 같다")
    void 막힌_메시지가_있는_방이_늘어도_쿼리_수가_같다() {
        long few = countBlockedRoomListQueries("e", 2);
        long many = countBlockedRoomListQueries("f", 15);

        assertThat(many)
                .as("방 2개일 때 %d회, 15개일 때 %d회", few, many)
                .isEqualTo(few);
    }

    @Test
    @DisplayName("탈퇴하면 참여한 방과 메시지가 지워지고, 남들끼리의 방과 메시지는 남는다")
    void 탈퇴하면_참여한_방과_메시지만_지워진다() {
        DmMember earlier = testMembers.create("earlier");
        DmMember leaver = testMembers.create("leaver");
        DmMember friend = testMembers.create("friend");
        DmMember third = testMembers.create("third");
        // 탈퇴하는 사람이 id가 작은 쪽인 방과 큰 쪽인 방 모두
        Long withFriend = talk(leaver, friend, 3);
        Long withEarlier = talk(leaver, earlier, 2);
        assertThat(chatRoomRepository.findById(withFriend).orElseThrow().getUser1Id()).isEqualTo(leaver.getId());
        assertThat(chatRoomRepository.findById(withEarlier).orElseThrow().getUser2Id()).isEqualTo(leaver.getId());
        Long others = talk(friend, third, 2);
        flushAndClear();

        dmMemberService.apply(MemberEvent.withdrawn(leaver.getId(), leaver.getVersion()));
        flushAndClear();

        assertThat(chatRoomRepository.findById(withFriend)).isEmpty();
        assertThat(chatRoomRepository.findById(withEarlier)).isEmpty();
        assertThat(chatRoomRepository.findById(others)).isPresent();
        assertThat(chatMessageRepository.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("탈퇴 쿼리 수는 메시지가 늘어도 같다")
    void 메시지가_늘어도_탈퇴_쿼리_수가_같다() {
        long few = countWithdrawalQueries("c", 2);
        long many = countWithdrawalQueries("d", 30);

        assertThat(many)
                .as("메시지 2개일 때 %d회, 30개일 때 %d회", few, many)
                .isEqualTo(few);
    }

    @Test
    @DisplayName("상대의 사본이 없거나 탈퇴한 방은 목록에서 빠진다")
    void 상대가_없는_방은_목록에서_빠진다() {
        DmMember me = testMembers.create("me");
        Long roomId = talk(me, testMembers.create("stay"), 1);
        ChatRoom orphan = new ChatRoom();
        orphan.setUser1Id(me.getId());
        orphan.setUser2Id(me.getId() + 1000);
        chatRoomRepository.save(orphan);
        // 탈퇴 이벤트를 반영한 뒤에 열린 방이 남은 경우
        DmMember gone = testMembers.create("gone");
        dmMemberService.apply(MemberEvent.withdrawn(gone.getId(), 0));
        ChatRoom afterWithdrawal = new ChatRoom();
        afterWithdrawal.setUser1Id(me.getId());
        afterWithdrawal.setUser2Id(gone.getId());
        chatRoomRepository.save(afterWithdrawal);
        flushAndClear();

        assertThat(chatService.getRooms(me.getId())).extracting(ChatRoomDto::getRoomId).containsExactly(roomId);
    }

    @Test
    @DisplayName("이미 있는 방을 열 때는 회원 사본, 차단, 방을 한 번씩만 조회한다")
    void 이미_있는_방을_열_때_쿼리_수() {
        DmMember me = testMembers.create("opener");
        DmMember partner = testMembers.create("opened");
        Long roomId = chatService.openRoom(me.getId(), partner.getId());
        flushAndClear();

        Statistics statistics = statistics();
        assertThat(chatService.openRoom(me.getId(), partner.getId())).isEqualTo(roomId);
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(3);
    }

    private long countRoomListQueries(String prefix, int roomCount) {
        DmMember me = testMembers.create(prefix + "me");
        for (int i = 0; i < roomCount; i++) {
            talk(testMembers.create(prefix + i), me, 1);
        }
        flushAndClear();

        Statistics statistics = statistics();
        assertThat(chatService.getRooms(me.getId())).hasSize(roomCount);
        return statistics.getPrepareStatementCount();
    }

    private long countBlockedRoomListQueries(String prefix, int roomCount) {
        DmMember me = testMembers.create(prefix + "me");
        for (int i = 0; i < roomCount; i++) {
            DmMember partner = testMembers.create(prefix + i);
            Long roomId = talk(partner, me, 1);
            dmBlockService.apply(BlockEvent.block(me.getId(), partner.getId(), i + 1));
            chatService.sendMessage(partner.getId(), roomId, "막힌 메시지");
        }
        flushAndClear();

        Statistics statistics = statistics();
        assertThat(chatService.getRooms(me.getId())).hasSize(roomCount)
                .allMatch(room -> room.getLastMessage().equals("m0"));
        return statistics.getPrepareStatementCount();
    }

    private long countWithdrawalQueries(String prefix, int messageCount) {
        DmMember leaver = testMembers.create(prefix + "out");
        talk(leaver, testMembers.create(prefix + "stay"), messageCount);
        flushAndClear();

        Statistics statistics = statistics();
        dmMemberService.apply(MemberEvent.withdrawn(leaver.getId(), leaver.getVersion()));
        entityManager.flush();
        return statistics.getPrepareStatementCount();
    }

    /** 두 사람의 방을 열고 번갈아 messageCount개를 보낸다 */
    private Long talk(DmMember first, DmMember second, int messageCount) {
        Long roomId = chatService.openRoom(first.getId(), second.getId());
        for (int i = 0; i < messageCount; i++) {
            chatService.sendMessage(i % 2 == 0 ? first.getId() : second.getId(), roomId, "m" + i);
        }
        return roomId;
    }

    // 저장한 엔티티가 영속성 컨텍스트에 남아 있으면 조회 쿼리가 나가지 않으므로 비운다
    private void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }

    private Statistics statistics() {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        return statistics;
    }
}
