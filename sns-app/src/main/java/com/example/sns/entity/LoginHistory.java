package com.example.sns.entity;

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
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 로그인 시도 한 번당 한 행(시도 제한에 막힌 것은 첫 번째만). 비밀번호와 토큰은 남기지 않고, 없는 아이디로 온 시도는 입력값도 남기지 않는다
 * (아이디 칸에 비밀번호를 잘못 넣는 경우가 있다).
 */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
// 보관 기간이 지난 행을 지우는 조건
@Table(indexes = @Index(name = "idx_login_history_created", columnList = "createdAt"))
public class LoginHistory {

    public enum Result {
        SUCCESS, WRONG_PASSWORD, UNKNOWN_USERNAME, SUSPENDED,
        /** 비밀번호는 맞았지만 탈퇴 유예 중이라 토큰을 주지 않음 */
        WITHDRAWAL_PENDING,
        /** 시도 제한에 걸림. 막힌 뒤 첫 시도만 남긴다 */
        BLOCKED_ACCOUNT, BLOCKED_IP
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 연관관계와 외래 키를 두지 않는다. 계정을 훔친 사람이 탈퇴시켜도 접속 기록은 보관 기간까지 남아야 한다
    private Long userId;

    // MySQL ENUM으로 만들어지면 ddl-auto=update가 바꾸지 않아, 나중에 더한 값의 저장이 실패한다
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, columnDefinition = "varchar(20)")
    private Result result;

    /** 마스킹하지 않은 전체 IP. 길이 45는 IPv6 표기의 최대 길이 */
    @Column(nullable = false, length = 45)
    private String ip;

    @Column(length = 32)
    private String requestId;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    public LoginHistory(Long userId, Result result, String ip, String requestId, LocalDateTime createdAt) {
        this.userId = userId;
        this.result = result;
        this.ip = ip;
        this.requestId = requestId;
        this.createdAt = createdAt;
    }
}
