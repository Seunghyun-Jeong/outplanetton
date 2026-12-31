package com.example.dm.repository;

import com.example.dm.entity.ChatMessage;
import com.example.dm.entity.ChatRoom;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ChatMessageRepository extends JpaRepository<ChatMessage, Long> {

    /** 상대에게 전달되지 않은 메시지는 보낸 사람에게만 보인다. 대화를 읽는 쿼리에서 빠뜨리면 막은 메시지가 새어 나간다 */
    String VISIBLE_TO_ME = "(m.undelivered = false OR m.senderId = :meId)";

    /** 방의 최신 메시지 묶음 (처음 열 때와 다시 맞출 때) */
    @Query("SELECT m FROM ChatMessage m WHERE m.room = :room AND " + VISIBLE_TO_ME + " "
            + "ORDER BY m.createdAt DESC, m.id DESC")
    Slice<ChatMessage> findLatest(@Param("room") ChatRoom room, @Param("meId") Long meId, Pageable pageable);

    /**
     * 화면 맨 위 메시지보다 먼저 보낸 메시지 묶음 ("이전 메시지 보기").
     * 페이지 번호로 읽으면 방을 연 뒤 오간 메시지만큼 밀려서, 이미 보이는 메시지가 다시 붙는다.
     */
    @Query("SELECT m FROM ChatMessage m WHERE m.room = :room AND " + VISIBLE_TO_ME + " "
            + "AND (m.createdAt < :beforeAt OR (m.createdAt = :beforeAt AND m.id < :beforeId)) "
            + "ORDER BY m.createdAt DESC, m.id DESC")
    Slice<ChatMessage> findByRoomBefore(@Param("room") ChatRoom room,
                                        @Param("meId") Long meId,
                                        @Param("beforeAt") LocalDateTime beforeAt,
                                        @Param("beforeId") Long beforeId,
                                        Pageable pageable);

    /**
     * 방 목록용: 각 방의 마지막 메시지를 쿼리 한 번에 가져온다.
     * 방마다 따로 조회하면 방 수만큼 쿼리가 나가므로(N+1) 묶어서 조회한다.
     * 여기에 VISIBLE_TO_ME를 넣으면 방의 메시지 행을 모두 읽게 되어, 안 보이는 방만 findLastVisibleMessages로 다시 찾는다.
     */
    @Query("SELECT m FROM ChatMessage m "
            + "WHERE m.id IN (SELECT MAX(m2.id) FROM ChatMessage m2 "
            + "               WHERE m2.room.id IN :roomIds GROUP BY m2.room.id)")
    List<ChatMessage> findLastMessages(@Param("roomIds") Collection<Long> roomIds);

    @Query("SELECT found FROM ChatMessage found "
            + "WHERE found.id IN (SELECT MAX(m.id) FROM ChatMessage m "
            + "                   WHERE m.room.id IN :roomIds AND " + VISIBLE_TO_ME + " GROUP BY m.room.id)")
    List<ChatMessage> findLastVisibleMessages(@Param("roomIds") Collection<Long> roomIds, @Param("meId") Long meId);

    /** 방 목록용: 방별로 상대가 보냈고 내가 안 읽은 메시지 수 */
    @Query("SELECT m.room.id, COUNT(m) FROM ChatMessage m "
            + "WHERE m.room.id IN :roomIds AND m.senderId <> :meId AND m.isRead = false "
            + "GROUP BY m.room.id")
    List<Object[]> countUnreadByRoomIds(@Param("roomIds") Collection<Long> roomIds,
                                        @Param("meId") Long meId);

    /** 방에서 상대가 보냈고 내가 안 읽은 메시지 */
    @Query("SELECT m.id FROM ChatMessage m WHERE m.room = :room AND m.senderId <> :meId AND m.isRead = false")
    List<Long> findUnreadIds(@Param("room") ChatRoom room, @Param("meId") Long meId);

    /**
     * 읽음 처리. 방 전체가 아니라 id로 바꾸는 이유는, 보낸 사람 화면에 알리는 메시지와 실제로 바꾸는 메시지가 같아야 해서다.
     * 벌크 UPDATE는 영속성 컨텍스트를 거치지 않고 DB로 바로 나가므로,
     * 이미 로드된 엔티티가 옛 값을 들고 있지 않도록 컨텍스트를 비운다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE ChatMessage m SET m.isRead = true, m.readHidden = :hidden "
            + "WHERE m.id IN :ids AND m.isRead = false")
    int markAsRead(@Param("ids") Collection<Long> ids, @Param("hidden") boolean hidden);

    /** 헤더 배지용: 내가 안 읽은 메시지 전체 수. 탈퇴 유예 중인 사람이 보낸 것은 방이 안 보이므로 뺀다 */
    @Query("SELECT COUNT(m) FROM ChatMessage m "
            + "WHERE (m.room.user1Id = :meId OR m.room.user2Id = :meId) "
            + "AND m.senderId <> :meId AND m.isRead = false "
            + "AND NOT EXISTS (SELECT sender.id FROM DmMember sender "
            + "                WHERE sender.id = m.senderId AND sender.withdrawalPending = true)")
    long countTotalUnread(@Param("meId") Long meId);

    /** 회원 탈퇴용. 회원이 참여한 방의 메시지를 상대가 보낸 것까지 지운다 */
    @Modifying
    @Query("DELETE FROM ChatMessage m WHERE m.room.id IN "
            + "(SELECT r.id FROM ChatRoom r WHERE r.user1Id = :userId OR r.user2Id = :userId)")
    void deleteAllByRoomParticipant(@Param("userId") Long userId);
}
