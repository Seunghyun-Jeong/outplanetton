package com.example.dm.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 1:1 채팅방.
 * 두 사람 조합당 방은 하나만 존재한다.
 * 어느 쪽이 먼저 열어도 같은 방을 찾을 수 있도록 id가 작은 쪽을 항상 user1에 둔다.
 * 회원은 id로만 가진다. 회원 테이블은 본 앱의 스키마에 있어 JOIN할 수 없다.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(
        name = "chat_room",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_chat_room_users",
                columnNames = {"user1_id", "user2_id"}
        )
)
public class ChatRoom {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * 참여자 중 id가 작은 쪽.
     * 컬럼 이름을 적는 이유: 적지 않으면 user1id, user2id가 되어 유니크 제약이 안 걸리고 운영 DB에는 새 컬럼이 생긴다.
     */
    @Column(name = "user1_id", nullable = false)
    private Long user1Id;

    /** 참여자 중 id가 큰 쪽 */
    @Column(name = "user2_id", nullable = false)
    private Long user2Id;

    private LocalDateTime createdAt = LocalDateTime.now();

    /** 전달된 마지막 메시지의 시각. 방 목록의 시각과 정렬은 보이는 메시지가 없을 때만 이 값을 쓴다 */
    private LocalDateTime lastMessageAt = LocalDateTime.now();

    /** 이 방에 참여 중인 사람인지 */
    public boolean hasParticipant(Long userId) {
        return user1Id.equals(userId) || user2Id.equals(userId);
    }

    /** 나를 기준으로 상대방의 id를 돌려준다 */
    public Long getPartnerIdOf(Long userId) {
        return user1Id.equals(userId) ? user2Id : user1Id;
    }
}
