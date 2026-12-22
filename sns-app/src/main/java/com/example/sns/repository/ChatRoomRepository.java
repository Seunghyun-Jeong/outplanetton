package com.example.sns.repository;

import com.example.sns.entity.ChatRoom;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ChatRoomRepository extends JpaRepository<ChatRoom, Long> {

    /** 두 사람의 방 찾기 (user1에는 항상 id가 작은 쪽이 들어 있다) */
    Optional<ChatRoom> findByUser1IdAndUser2Id(Long user1Id, Long user2Id);

    /** 내가 참여한 방을 최근 대화 순으로 */
    @Query("SELECT r FROM ChatRoom r "
            + "WHERE r.user1Id = :userId OR r.user2Id = :userId "
            + "ORDER BY r.lastMessageAt DESC")
    List<ChatRoom> findAllByParticipant(@Param("userId") Long userId);

    /** 회원 탈퇴용. 방의 메시지를 먼저 지운 뒤에 부른다 */
    @Modifying
    @Query("DELETE FROM ChatRoom r WHERE r.user1Id = :userId OR r.user2Id = :userId")
    void deleteAllByParticipant(@Param("userId") Long userId);
}
