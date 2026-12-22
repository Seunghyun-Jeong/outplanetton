package com.example.sns.entity;

import com.example.messages.member.MemberEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * DM이 읽는 회원 사본. 회원 이벤트로만 만들고 바꾼다. DM을 별도 앱으로 나누면 회원 테이블을 읽을 수 없다.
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

    public DmMember(MemberEvent event) {
        this.id = event.memberId();
        this.version = event.version();
        this.username = event.username();
        this.profileImageUrl = event.profileImageUrl();
        this.suspendedUntil = event.suspendedUntil();
        this.withdrawn = event.withdrawn();
    }

    public boolean isSuspended() {
        return MemberEvent.isSuspensionActive(suspendedUntil);
    }
}
