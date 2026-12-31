package com.example.sns.entity;

import com.example.messages.member.MemberEvent;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Version;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;

@Getter
@Setter
@Entity
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User {
    /** 탈퇴를 요청하고 이 기간이 지나면 완전히 지운다. 화면 문구의 일수와 안내하는 삭제 날짜도 여기서 나온다 */
    public static final Duration WITHDRAWAL_GRACE_PERIOD = Duration.ofDays(30);

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * DM 회원 사본이 늦게 온 옛 이벤트를 거르는 기준. 같은 회원을 동시에 고치면 늦게 저장하는 쪽이 실패하는 낙관적 락이기도 하다.
     * primitive여야 새 회원 판단이 id 기준으로 남는다. DB 기본값은 이 컬럼이 생기기 전의 행과
     * SQL로 직접 넣는 행(perf/)을 0으로 채우려는 것
     */
    @Version
    @ColumnDefault("0")
    @Column(nullable = false)
    private long version;

    /**
     * 비밀번호를 바꾸거나 탈퇴를 요청할 때만 올라간다. 토큰에 담긴 값이 이보다 낮으면 무효다(TokenVersion).
     * 낙관적 락의 version은 프로필만 고쳐도 올라가 여기에 쓸 수 없다
     */
    @Setter(AccessLevel.NONE)
    @ColumnDefault("0")
    @Column(nullable = false)
    private long tokenVersion;

    @Column
    private String profileImageUrl;

    @Column(unique = true, nullable = false, length = 10)
    private String username;

    @Column(nullable = false)
    private String password;

    @Enumerated(EnumType.STRING)
    private Role role;

    @OneToMany(mappedBy = "author", cascade = CascadeType.REMOVE, orphanRemoval = true)
    private List<Post> posts = new ArrayList<>();

    @OneToMany(mappedBy = "author", cascade = CascadeType.REMOVE, orphanRemoval = true)
    private List<Comment> comments = new ArrayList<>();

    @OneToMany(mappedBy = "user", cascade = CascadeType.REMOVE, orphanRemoval = true)
    private List<PostLike> postLikes = new ArrayList<>();

    @OneToMany(mappedBy = "user", cascade = CascadeType.REMOVE, orphanRemoval = true)
    private List<CommentLike> commentLikes = new ArrayList<>();

    /** 내가 다른 사람을 팔로우한 기록 */
    @OneToMany(mappedBy = "follower", cascade = CascadeType.REMOVE, orphanRemoval = true)
    private List<Follow> following = new ArrayList<>();

    /** 다른 사람이 나를 팔로우한 기록 */
    @OneToMany(mappedBy = "following", cascade = CascadeType.REMOVE, orphanRemoval = true)
    private List<Follow> followers = new ArrayList<>();

    /** 기기별 로그인 기록 (탈퇴하면 남은 세션도 함께 사라진다) */
    @OneToMany(mappedBy = "user", cascade = CascadeType.REMOVE, orphanRemoval = true)
    private List<RefreshToken> refreshTokens = new ArrayList<>();

    /** 내가 넣은 신고 */
    @OneToMany(mappedBy = "reporter", cascade = CascadeType.REMOVE, orphanRemoval = true)
    private List<Report> reportsMade = new ArrayList<>();

    /** 내가 받은 신고 */
    @OneToMany(mappedBy = "targetUser", cascade = CascadeType.REMOVE, orphanRemoval = true)
    private List<Report> reportsReceived = new ArrayList<>();

    @Column
    private LocalDateTime suspendedUntil;

    /** 값이 있으면 탈퇴 유예 중이다. 다른 사람에게는 없는 회원이고, 다시 로그인해 취소하면 그대로 돌아온다 */
    @Setter(AccessLevel.NONE)
    private LocalDateTime withdrawalRequestedAt;

    public enum Role {
        USER, ADMIN
    }

    public void updateUsername(String newUsername) {
        this.username = newUsername;
    }

    public void changePassword(String encodedPassword) {
        this.password = encodedPassword;
        this.tokenVersion++;
    }

    /** 모든 기기의 토큰을 무효로 한다(changePassword와 같은 방식) */
    public void requestWithdrawal(LocalDateTime now) {
        this.withdrawalRequestedAt = now;
        this.tokenVersion++;
    }

    public void cancelWithdrawal() {
        this.withdrawalRequestedAt = null;
    }

    public boolean isWithdrawalPending() {
        return withdrawalRequestedAt != null;
    }

    /** 이 시각이 지나면 삭제 작업이 지운다. 탈퇴 유예 중일 때만 부른다 */
    public LocalDateTime scheduledDeletionAt() {
        return withdrawalRequestedAt.plus(WITHDRAWAL_GRACE_PERIOD);
    }

    public boolean isSuspended() {
        return MemberEvent.isSuspensionActive(suspendedUntil);
    }
}
