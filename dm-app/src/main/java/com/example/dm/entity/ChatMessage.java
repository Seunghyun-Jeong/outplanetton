package com.example.dm.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;

/**
 * 채팅 메시지.
 * 대화방에서는 최신순으로 (보낸 시각, id)를 기준 삼아 "이 앞부터" 끊어 읽으므로 그 순서 그대로 인덱스를 둔다.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "chat_message", indexes = {
        @Index(name = "idx_chat_message_room_created", columnList = "room_id, createdAt, id"),
        // 안 읽은 DM 수: 방마다 안 읽은 메시지만 인덱스 안에서 센다 (보낸 사람까지 들어 있어 행을 열지 않는다)
        @Index(name = "idx_chat_message_room_read", columnList = "room_id, isRead, sender_id")
})
public class ChatMessage {
    /** 컬럼 길이, 서버 검증, 대화방 화면의 입력 제한({@code GET /api/chats/{roomId}})이 같이 쓴다 */
    public static final int MAX_CONTENT_LENGTH = 1000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "room_id", nullable = false)
    private ChatRoom room;

    @Column(nullable = false)
    private Long senderId;

    @Column(nullable = false, length = MAX_CONTENT_LENGTH)
    private String content;

    /** 상대방이 읽었는지 (안읽음 수 계산에 사용) */
    private boolean isRead = false;

    /** 보낸 뒤 수정했는지 ("수정됨" 표시용) */
    private boolean isEdited = false;

    /**
     * 삭제했는지. 행을 지우지 않고 표시만 바꾸는 이유는
     * 그 자리에 "삭제된 메시지입니다"를 그려야 하기 때문이다.
     * 삭제 시 content 는 비운다 (안 읽힌 내용이라 보관할 이유가 없다).
     */
    private boolean isDeleted = false;

    /**
     * 상대가 보낸 사람을 차단한 동안 보내 상대에게는 보이지 않는 메시지. 해제해도 전달하지 않는다.
     * 이런 메시지는 isRead와 readHidden을 함께 true로 저장한다. 안 읽은 수 쿼리와 읽음 처리가 따로 거르지 않아도 되고,
     * 안 읽은 수를 idx_chat_message_room_read만으로 세는 것도 그대로다.
     */
    // DB 기본값은 롤링 배포나 롤백 중에 옛 dm-app이 두 컬럼 없이 INSERT해도 저장되게 하려는 것이다
    @ColumnDefault("false")
    private boolean undelivered = false;

    /** 읽음 처리했지만 보낸 사람에게는 읽음을 알리지 않는 메시지 */
    @ColumnDefault("false")
    private boolean readHidden = false;

    private LocalDateTime createdAt = LocalDateTime.now();

    /** 쿼리에서 거를 때는 ChatMessageRepository.VISIBLE_TO_ME */
    public boolean isVisibleTo(Long userId) {
        return !undelivered || senderId.equals(userId);
    }
}
