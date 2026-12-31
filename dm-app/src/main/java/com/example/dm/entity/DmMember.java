package com.example.dm.entity;

import com.example.messages.member.MemberEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;

/**
 * DM이 읽는 회원 사본. 회원 이벤트로만 만들고 바꾼다. 회원 테이블은 본 앱의 스키마에 있어 읽을 수 없다.
 *
 * 탈퇴한 사본도 id와 withdrawn만 남긴 채 지우지 않는다. 늦게 온 옛 이벤트가 되살리지 못하게 하려는 것이다.
 * username에 유니크를 걸지 않는다. 회원마다 파티션이 달라, 이름을 넘겨받은 회원의 이벤트가 먼저 반영될 수 있다.
 */
@Entity
@Table(name = "dm_member")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DmMember {

    /** 회원 id를 그대로 쓴다 */
    @Id
    private Long id;

    /** 마지막으로 반영한 이벤트의 회원 버전 */
    private long version;

    @Column(length = 10)
    private String username;

    private String profileImageUrl;

    private LocalDateTime suspendedUntil;

    private boolean withdrawn;

    /** 토큰의 값이 이보다 낮으면 거절한다. DB 기본값은 이 컬럼이 생기기 전의 행을 0으로 채우려는 것 */
    @ColumnDefault("0")
    @Column(nullable = false)
    private long tokenVersion;

    /** 탈퇴 유예 중. 상대에게는 없는 회원이지만 취소하면 돌아오므로 방과 메시지는 남긴다. DB 기본값의 이유는 tokenVersion과 같다 */
    @ColumnDefault("false")
    @Column(nullable = false)
    private boolean withdrawalPending;

    public DmMember(MemberEvent event) {
        this.id = event.memberId();
        this.version = event.version();
        this.username = event.username();
        this.profileImageUrl = event.profileImageUrl();
        this.suspendedUntil = event.suspendedUntil();
        this.withdrawn = event.withdrawn();
        this.tokenVersion = event.tokenVersion();
        this.withdrawalPending = event.withdrawalPending();
    }

    /** 상대에게 없는 회원인지 (삭제됐거나 탈퇴 유예 중) */
    public boolean isHidden() {
        return withdrawn || withdrawalPending;
    }

    public boolean isSuspended() {
        return MemberEvent.isSuspensionActive(suspendedUntil);
    }
}
