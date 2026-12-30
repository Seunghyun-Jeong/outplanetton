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
     * 비밀번호를 바꿀 때만 올라간다. 토큰에 담긴 값이 이보다 낮으면 무효다(TokenVersion).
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

    public boolean isSuspended() {
        return MemberEvent.isSuspensionActive(suspendedUntil);
    }
}
