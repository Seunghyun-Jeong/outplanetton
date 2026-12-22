package com.example.notification.entity;

import com.example.messages.notification.NotificationEvent.DeletedTarget;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 삭제 이벤트를 반영한 대상(회원, 글, 댓글)의 기록.
 *
 * 알림 쪽은 회원, 글, 댓글 테이블을 읽지 않으므로, 삭제보다 늦게 처리되는 생성 이벤트를 이 기록으로 걸러 낸다.
 *
 * 생성과 삭제가 서로 다른 파티션에서 거의 동시에 처리되면(둘 다 커밋 전) 지워진 대상의 알림이 한 건 남을 수 있다.
 * 목록에서는 빠지고 배지는 알림 목록을 열어 읽음 처리하면 맞춰진다. 드물고 해가 작아 락을 추가하지 않는다.
 *
 * DLT 보관 기간(14일)이 지나면 지운다.
 */
@Entity
@Getter
@NoArgsConstructor
@Table(indexes = {
        // 정리 작업이 오래된 기록을 범위로 지운다
        @Index(name = "idx_deleted_target_deleted_at", columnList = "deletedAt")
})
public class DeletedNotificationTarget extends AssignedIdEntity {

    @Id
    @Column(length = 30)
    private String id;

    @Column(nullable = false)
    private LocalDateTime deletedAt;

    public DeletedNotificationTarget(DeletedTarget target) {
        this.id = keyOf(target.kind(), target.id());
        this.deletedAt = LocalDateTime.now();
    }

    public static String keyOf(DeletedTarget.Kind kind, Long id) {
        return kind + ":" + id;
    }
}
