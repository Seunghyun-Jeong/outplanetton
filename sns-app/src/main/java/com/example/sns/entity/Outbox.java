package com.example.sns.entity;

import com.example.messages.notification.NotificationTopic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;

/**
 * 아직 Kafka로 보내지 않은 이벤트(알림, 회원, 차단)를 적어 두는 테이블(Outbox).
 * 테이블 이름 notification_outbox와 컬럼 이름 recipient_id는 알림 전용이던 때의 것을 그대로 둔다. 이미 쌓인 행과
 * 측정 스크립트(perf/)가 쓴다.
 *
 * 이 테이블에 회원 이벤트가 들어간 버전은 롤링 배포하지 않고 옛 본 앱을 모두 내린 뒤 띄운다. 옛 릴레이는 topic을 몰라
 * 회원 이벤트를 알림 토픽으로 보내고 처리됨으로 적으며, 옛 서버가 고친 회원은 버전이 오르지 않아 그 변경이 회원 사본에
 * 반영되지 않는다.
 *
 * 좋아요와 같은 트랜잭션에서 한 행을 넣는다. 그래서 좋아요가 커밋되면 이 행도 반드시 남고,
 * 롤백되면 이 행도 없다. Kafka로 보내는 일은 릴레이가 나중에 따로 한다. 커밋 직후 서버가 죽어도
 * 행이 남아 있으니 다시 살아난 뒤(또는 다른 서버가) 이어서 보낸다.
 *
 * 처리한 행을 바로 지우지 않고 processedAt을 남기는 이유: "알림이 안 왔다"는 문의에서
 * 이벤트가 안 생긴 건지, 릴레이가 막힌 건지, 반영 뒤의 문제인지를 나눠 볼 수 있고,
 * processedAt - createdAt이 곧 Kafka가 받기까지의 지연이라 잴 수 있다. 오래된 행은 릴레이가 끊어서 지운다.
 *
 * id 순서가 곧 발생 순서다. 릴레이가 id 순으로 Kafka에 보내야 좋아요 뒤의 취소가 먼저 반영되는 일이 없다.
 */
@Entity
@Getter
@NoArgsConstructor
@Table(name = "notification_outbox", indexes = {
        // 릴레이가 매초 "처리도 실패도 안 된 행을 id 순으로" 읽는다. 지난 행이 쌓여도 이 범위만 읽는다
        @Index(name = "idx_outbox_pending", columnList = "processedAt, failedAt, id")
})
public class Outbox {

    /** 실패한 오류 메시지는 원인 파악에 앞부분이면 충분하다 */
    private static final int MAX_ERROR_LENGTH = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 36)
    private String eventId;

    /** 기본값은 이 컬럼이 생기기 전의 행이 알림 토픽으로 가게 하려는 것 */
    @Column(nullable = false, length = 100)
    @ColumnDefault("'" + NotificationTopic.NAME + "'")
    private String topic;

    /** Kafka 메시지 키(알림은 받는 사람 id, 회원 이벤트는 회원 id, 차단 이벤트는 차단한 회원 id). 실패한 키의 뒤 행만 미루려고 본문과 따로 둔다 */
    @Column(name = "recipient_id")
    private Long messageKey;

    /** 이벤트를 JSON으로 적은 것. 릴레이가 이 JSON을 그대로 Kafka 메시지 값으로 보낸다 */
    @Column(nullable = false, length = 2000)
    private String payload;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    /** 이 이벤트를 만든 요청의 ID. 릴레이는 다른 스레드라 MDC로 이어지지 않아 행에 적는다. 요청 밖에서 생겼으면 null */
    @Column(length = 32)
    private String requestId;

    private LocalDateTime processedAt;

    private int attempts;

    /** 재시도 상한을 넘겨 더 이상 시도하지 않는 행. 지우지 않고 남겨 원인을 본다 */
    private LocalDateTime failedAt;

    @Column(length = MAX_ERROR_LENGTH)
    private String lastError;

    public Outbox(String topic, String eventId, Long messageKey, String payload, LocalDateTime createdAt,
                  String requestId) {
        this.topic = topic;
        this.eventId = eventId;
        this.messageKey = messageKey;
        this.payload = payload;
        this.createdAt = createdAt;
        this.requestId = requestId;
    }

    /** 실패를 한 번 센다. 상한에 닿으면 실패로 확정하고 true를 돌려준다 */
    public boolean recordFailure(String error, int maxAttempts, LocalDateTime now) {
        attempts++;
        lastError = error != null && error.length() > MAX_ERROR_LENGTH ? error.substring(0, MAX_ERROR_LENGTH) : error;
        if (attempts >= maxAttempts) {
            failedAt = now;
            return true;
        }
        return false;
    }
}
