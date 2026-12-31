package com.example.sns.repository;

import com.example.messages.auth.AccessToken;
import com.example.messages.auth.TokenVersion;
import com.example.messages.web.NotFoundException;
import com.example.sns.entity.User;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {
    /**
     * 없는 회원의 404. require(id)를 두지 않는 것은, findById를 감싼 메서드가 있으면 다른 회원을 찾는 코드가
     * findActiveById 대신 그것을 써서 탈퇴 유예 중인 회원이 보일 수 있어서다
     */
    static NotFoundException notFound() {
        return new NotFoundException("유저를 찾을 수 없습니다.");
    }

    boolean existsByUsername(String username);
    Optional<User> findByUsername(String username);

    /**
     * 다른 사람을 id로 찾을 때 쓴다. 탈퇴 유예 중인 회원은 없는 회원이다.
     * 관리자 화면은 삭제 전까지 볼 수 있어야 해서 findById를 쓴다
     */
    default Optional<User> findActiveById(Long id) {
        return findById(id).filter(user -> !user.isWithdrawalPending());
    }

    /** 유예 기간이 지난 회원의 id (id 순서) */
    @Query("SELECT u.id FROM User u WHERE u.withdrawalRequestedAt <= :cutoff AND u.id > :afterId ORDER BY u.id")
    List<Long> findWithdrawalExpiredIds(@Param("cutoff") LocalDateTime cutoff, @Param("afterId") Long afterId,
                                        Limit limit);

    /** 액세스 토큰의 주인. 탈퇴했거나 비밀번호 변경 전의 토큰이면 빈 값 */
    default Optional<User> findByAccessToken(AccessToken token) {
        return findById(token.userId())
                .filter(user -> !TokenVersion.isOutdated(token.tokenVersion(), user.getTokenVersion()));
    }

    /**
     * 좋아요, 저장과 그 취소는 회원 행부터 잠가(FOR UPDATE) 같은 사람의 요청을 차례로 처리한다. 트랜잭션의 첫 쿼리여야 한다.
     * 잠그지 않으면 취소된 행이 유니크 인덱스에 잠깐 남아 있는 동안 INSERT 둘이 공유 잠금(S)을 같이 잡고 서로를 기다려
     * 데드락이 난다. MySQL 8.4에서 SQL만으로 잰 값(좋아요 2세션 + 취소 1세션, 9,000건)은 데드락이 INSERT IGNORE만 206건,
     * ON DUPLICATE KEY UPDATE 49건, 회원 행 잠금 0건이었다.
     * 감수하는 것: 이 회원 행을 외래 키로 참조하는 다른 저장(팔로우 등)도 잠깐 기다린다(대기 시간은 재지 않음).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.username = :username")
    Optional<User> findByUsernameForUpdate(@Param("username") String username);

    /** 좋아요, 저장과 그 취소의 회원 행 잠금. 트랜잭션의 첫 쿼리여야 한다 */
    default User lockByUsername(String username) {
        return findByUsernameForUpdate(username).orElseThrow(UserRepository::notFound);
    }

    /** 팔로우, 차단, 탈퇴의 회원 행 잠금(FOR UPDATE). 두 회원을 잠그는 순서와 이유는 lockActorAndTarget */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") Long id);

    /** 팔로우, 차단 상대의 회원 행 공유 잠금(FOR SHARE) */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("SELECT u FROM User u WHERE u.id = :id")
    Optional<User> findByIdForShare(@Param("id") Long id);

    /**
     * 팔로우와 차단처럼 두 회원이 걸린 요청의 잠금. 트랜잭션의 첫 쿼리여야 하고, 상대가 없으면 빈 값이다.
     * id가 작은 쪽부터 잠근다. 내 행은 배타(같은 사람의 요청을 차례로 처리), 상대는 공유 잠금이다.
     * 상대의 공유 잠금은 INSERT의 외래 키 확인이 어차피 잡는 것을 순서에 맞춰 미리 잡는 것이다. 내 행만 잠그면 서로 동시에
     * 팔로우한 두 사람이 상대 행을 기다려 데드락이 난다. MySQL 8.4에서 SQL만으로 1회씩 잰 값은 서로 팔로우와 취소 3,000건에
     * 데드락이 내 행만 749건, 이 방식 0건이고, 16명이 한 계정을 팔로우할 때 두 행 모두 배타 550건/s, 이 방식 1,883건/s였다.
     * 감수하는 것: 유니크 인덱스에서 이웃한 회원들이 같은 계정을 취소한 직후 동시에 다시 팔로우하면 갭 잠금 때문에 드물게
     * 데드락이 난다(6,400건 중 44건, 새 팔로우만 4,800건은 0건).
     */
    default Optional<User> lockActorAndTarget(Long actorId, Long targetId) {
        if (actorId < targetId) {
            lockActor(actorId);
            return findByIdForShare(targetId);
        }
        Optional<User> target = findByIdForShare(targetId);
        lockActor(actorId);
        return target;
    }

    /** 내 회원 행만 배타 잠금. 상대 행을 바꾸지 않는 취소, 해제에서 같은 사람의 요청을 차례로 처리한다 */
    default void lockActor(Long actorId) {
        findByIdForUpdate(actorId).orElseThrow(UserRepository::notFound);
    }

    /**
     * 차단 이벤트에 담을 버전. 내 행을 배타 잠금한 뒤에 부른다.
     * 엔티티의 강제 버전 증가(FORCE_INCREMENT)가 아니라 UPDATE한 뒤 DB 값을 읽는다. 영속성 컨텍스트에 이미 올라와 있는
     * User의 버전이 무엇이든 DB에 있는 값이 나온다.
     */
    @Modifying
    @Query("UPDATE User u SET u.version = u.version + 1 WHERE u.id = :id")
    void increaseVersion(@Param("id") Long id);

    @Query("SELECT u.version FROM User u WHERE u.id = :id")
    long findVersionById(@Param("id") Long id);

    /** 멘션된 아이디들을 한 번에 조회한다 (아이디마다 조회하면 쿼리가 그 수만큼 나간다) */
    List<User> findByUsernameIn(Collection<String> usernames);
    List<User> findBySuspendedUntilAfterOrderBySuspendedUntilAsc(LocalDateTime dateTime);

    /** 아이디로 유저 검색 (정지, 탈퇴 유예 중인 유저와 보는 사람의 차단 관계는 제외). 별칭 a는 조건 상수가 읽는다 */
    @Query("SELECT a FROM User a "
            + "WHERE LOWER(a.username) LIKE LOWER(CONCAT('%', :keyword, '%')) "
            + "AND " + PostRepository.VISIBLE_AUTHOR
            + "AND " + PostRepository.NOT_BLOCKED
            + "ORDER BY a.username ASC")
    List<User> searchByUsername(@Param("keyword") String keyword,
                                @Param("viewerId") Long viewerId,
                                @Param("now") LocalDateTime now,
                                Pageable pageable);
}
