package com.example.notification.entity;

import com.example.messages.notification.NotificationType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 알림.
 * actor 가 recipient 에게 어떤 행동(type)을 해서 생긴 기록이다.
 *
 * 회원, 글, 댓글은 연관관계 없이 id만 담는다. 알림은 별도 앱과 별도 스키마라 그 테이블을 읽을 수도,
 * 외래 키를 걸 수도 없다. 화면에 필요한 값은 목록을 열 때 본 앱의 NotificationListService가 붙이고,
 * 대상이 지워지면 삭제 이벤트(NotificationEvent.Action.TARGET_DELETED)를 받아 지운다.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "notification", indexes = {
        // 안 읽은 알림 수: 받는 사람의 안 읽은 알림만 인덱스 안에서 센다 (페이지를 열 때마다 실행)
        @Index(name = "idx_notification_recipient_read", columnList = "recipient_id, isRead"),
        // 최근 알림 목록: 받는 사람 안에서 최신순으로 앞에서부터 읽는다
        @Index(name = "idx_notification_recipient_created", columnList = "recipient_id, createdAt"),
        // 대상이 지워질 때 그 알림을 찾아 지운다. 외래 키가 없어 DB가 인덱스를 대신 만들어 주지 않는다
        @Index(name = "idx_notification_actor", columnList = "actor_id"),
        @Index(name = "idx_notification_post", columnList = "post_id"),
        @Index(name = "idx_notification_comment", columnList = "comment_id")
})
public class Notification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 알림을 받는 사람 */
    @Column(name = "recipient_id", nullable = false)
    private Long recipientId;

    /** 알림을 발생시킨 사람 */
    @Column(name = "actor_id", nullable = false)
    private Long actorId;

    /**
     * ENUM이 아니라 문자열 컬럼으로 둔다.
     *
     * MySQL의 ENUM으로 두면 종류를 새로 추가할 때 컬럼에 값을 직접 넣어주기 전까지
     * 저장이 안 된다. ddl-auto=update는 컬럼을 새로 만들어주기만 하고
     * 이미 있는 컬럼의 정의는 바꾸지 않기 때문이다.
     * 실제로 MENTION을 추가하면서 저장이 잘리는 문제를 겪었다.
     */
    @Enumerated(EnumType.STRING)
    @Column(length = 20, columnDefinition = "varchar(20)")
    private NotificationType type;

    /** 좋아요·댓글 알림이 가리키는 게시글 (팔로우 알림은 없음) */
    @Column(name = "post_id")
    private Long postId;

    /** 댓글 알림이 가리키는 댓글 (내용 미리보기에 사용) */
    @Column(name = "comment_id")
    private Long commentId;

    private boolean isRead = false;

    /**
     * 저장 시각이 아니라 이벤트가 생긴 시각(occurredAt). 차단 때 그 전에 생긴 알림만 지운다. 저장 시각이면 밀려서 늦게
     * 저장된 차단 전 알림이 남고, DLT에 있던 옛 차단 이벤트를 다시 넣을 때 해제 뒤에 생긴 새 알림까지 지워진다.
     */
    private LocalDateTime createdAt;
}
