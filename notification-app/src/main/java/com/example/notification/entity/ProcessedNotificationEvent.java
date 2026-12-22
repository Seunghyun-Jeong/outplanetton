package com.example.notification.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 소비자가 반영을 마친 알림 이벤트의 eventId 기록. 같은 이벤트를 두 번 받으면 이 표로 걸러 낸다.
 *
 * Kafka는 같은 메시지를 두 번 이상 줄 수 있다(반영 도중 서버가 죽거나, 릴레이가 다시 보내거나, DLT를 다시 보낼 때).
 * 알림 쪽에서 따로 유니크 제약을 걸 수 없어서(댓글은 같은 알림이 여러 줄 정상) 이벤트 단위로 기록한다.
 * 알림 반영과 같은 트랜잭션에서 넣으므로 "반영했는데 기록이 없다"가 생기지 않는다.
 * 서버가 여러 대일 때 리밸런스 순간 두 소비자가 같은 이벤트를 동시에 넣으면 PK 위반으로 한쪽이 실패하고,
 * 재시도 때 "이미 있음"으로 정리된다.
 *
 * 줄은 DLT 보관 기간(14일)이 지나면 지운다. 그 안에는 DLT에서 다시 보낸 메시지도 막아야 해서다.
 */
@Entity
@Getter
@NoArgsConstructor
@Table(indexes = {
        // 정리 작업이 오래된 줄을 범위로 지운다
        @Index(name = "idx_processed_event_processed_at", columnList = "processedAt")
})
public class ProcessedNotificationEvent extends AssignedIdEntity {

    @Id
    @Column(length = 36, columnDefinition = "varchar(36)")
    private String eventId;

    @Column(nullable = false)
    private LocalDateTime processedAt;

    public ProcessedNotificationEvent(String eventId) {
        this.eventId = eventId;
        this.processedAt = LocalDateTime.now();
    }

    @Override
    public String getId() {
        return eventId;
    }
}
