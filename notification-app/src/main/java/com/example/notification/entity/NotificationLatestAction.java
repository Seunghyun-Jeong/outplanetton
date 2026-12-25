package com.example.notification.entity;

import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Version;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 좋아요와 팔로우처럼 취소가 있는 알림 종류의 "마지막으로 반영한 행동". 키는 종류, 받는 사람, 보낸 사람, 글이다.
 *
 * 순서가 바뀌어 온 이벤트를 걸러 내려는 것이다. 같은 받는 사람의 이벤트는 같은 파티션에서 순서대로 오지만,
 * 릴레이가 실패한 줄을 다시 보내거나 DLT에서 다시 보내면 오래된 좋아요가 취소 뒤에 도착해 지운 알림을 되살릴 수 있다.
 * 저장된 시각이 이벤트의 occurredAt보다 늦으면 그 이벤트는 오래된 것이라 버린다. 취소도 남겨야 늦게 온 좋아요를 알아본다.
 *
 * 기준 시각은 occurredAt(발행한 서버 시계)이다. 같은 사람이 좋아요와 취소를 누르는 간격은 수백 ms 이상이고
 * NTP로 맞춘 서버끼리 시계 차이는 그보다 훨씬 작다고 추정해서다(재 본 값은 아니다).
 *
 * 키를 문자열 하나로 만든 이유: 팔로우는 글이 NULL이라 (종류, 받는 사람, 보낸 사람, 글) 복합 유니크는
 * MySQL에서 NULL끼리 달라서 걸리지 않는다. 서버가 여러 대일 때의 리밸런스 경합은 ProcessedNotificationEvent처럼
 * PK 위반으로 한쪽이 실패하고 재시도로 정리된다.
 *
 * 줄이 이미 있을 때의 동시 갱신은 @Version(낙관적 락)으로 막는다. 리밸런스 중 파티션을 뺏겼는데 아직 처리 중인
 * 소비자(max.poll.interval 초과)와 새 소비자가 같은 키를 동시에 갱신하면, 버전이 없으면 나중에 커밋한 쪽이 이겨서
 * 오래된 이벤트가 이길 수 있다. 버전이 있으면 늦게 커밋한 쪽이 예외로 실패하고, 재시도 때 isNewerThan으로 정리된다. 줄은 DLT 보관 기간(14일)이 지나면 지운다.
 */
@Entity
@Getter
@NoArgsConstructor
@Table(indexes = {
        // 정리 작업이 오래된 줄을 범위로 지운다
        @Index(name = "idx_latest_action_updated_at", columnList = "updatedAt")
})
public class NotificationLatestAction extends AssignedIdEntity {

    @Id
    @Column(length = 100)
    private String id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, columnDefinition = "varchar(10)")
    private NotificationEvent.Action action;

    @Column(nullable = false)
    private LocalDateTime occurredAt;

    @Column(nullable = false)
    private LocalDateTime updatedAt;

    @Version
    private Long version;

    public NotificationLatestAction(NotificationEvent event) {
        this.id = keyOf(event);
        update(event);
    }

    public static String keyOf(NotificationEvent event) {
        return keyOf(event.type(), event.recipientId(), event.actorId(), event.postId());
    }

    /** 저장된 알림도 같은 키로 찾는다(NotificationService) */
    public static String keyOf(NotificationType type, Long recipientId, Long actorId, Long postId) {
        return type + ":" + recipientId + ":" + actorId + ":" + (postId != null ? postId : "");
    }

    /** 저장된 마지막 행동이 이 이벤트보다 늦은 것이면 이 이벤트는 오래된 것이다 */
    public boolean isNewerThan(NotificationEvent event) {
        return occurredAt.isAfter(event.occurredAt());
    }

    public void update(NotificationEvent event) {
        this.action = event.action();
        this.occurredAt = event.occurredAt();
        this.updatedAt = LocalDateTime.now();
    }
}
