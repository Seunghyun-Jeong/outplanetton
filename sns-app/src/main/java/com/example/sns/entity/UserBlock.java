package com.example.sns.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 차단 관계.
 * blocker 가 blocked 를 차단한다. 효과는 양방향이라 조회는 두 방향을 모두 본다.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(
        name = "user_block",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_user_block_blocker_blocked",
                columnNames = {"blocker_id", "blocked_id"}
        ),
        indexes = {
                @Index(name = "idx_user_block_blocked_blocker", columnList = "blocked_id, blocker_id"),
                @Index(name = "idx_user_block_blocker_blocked_at", columnList = "blocker_id, blockedAt, id")
        }
)
public class UserBlock {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 차단을 하는 사람 */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "blocker_id", nullable = false)
    private User blocker;

    /** 차단을 당하는 사람 */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "blocked_id", nullable = false)
    private User blocked;

    private LocalDateTime blockedAt = LocalDateTime.now();
}
