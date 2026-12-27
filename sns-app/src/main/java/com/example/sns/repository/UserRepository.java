package com.example.sns.repository;

import com.example.sns.entity.User;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {
    boolean existsByUsername(String username);
    Optional<User> findByUsername(String username);

    /**
     * 좋아요와 취소는 회원 행부터 잠가(FOR UPDATE) 같은 사람의 요청을 차례로 처리한다. 트랜잭션의 첫 쿼리여야 한다.
     * 잠그지 않으면 취소된 행이 유니크 인덱스에 잠깐 남아 있는 동안 INSERT 둘이 공유 잠금(S)을 같이 잡고 서로를 기다려
     * 데드락이 난다. MySQL 8.4에서 SQL만으로 잰 값(좋아요 2세션 + 취소 1세션, 9,000건)은 데드락이 INSERT IGNORE만 206건,
     * ON DUPLICATE KEY UPDATE 49건, 회원 행 잠금 0건이었다.
     * 감수하는 것: 이 회원 행을 외래 키로 참조하는 다른 저장(팔로우 등)도 잠깐 기다린다(대기 시간은 재지 않음).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.username = :username")
    Optional<User> findByUsernameForUpdate(@Param("username") String username);

    /** 팔로우와 취소의 회원 행 잠금(FOR UPDATE). 잠그는 순서와 이유는 FollowService.follow */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") Long id);

    /** 팔로우 상대의 회원 행 공유 잠금(FOR SHARE) */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("SELECT u FROM User u WHERE u.id = :id")
    Optional<User> findByIdForShare(@Param("id") Long id);

    /** 멘션된 아이디들을 한 번에 조회한다 (아이디마다 조회하면 쿼리가 그 수만큼 나간다) */
    List<User> findByUsernameIn(Collection<String> usernames);
    List<User> findBySuspendedUntilAfterOrderBySuspendedUntilAsc(LocalDateTime dateTime);

    /** 아이디로 유저 검색 (정지된 유저는 제외) */
    @Query("SELECT u FROM User u "
            + "WHERE LOWER(u.username) LIKE LOWER(CONCAT('%', :keyword, '%')) "
            + "AND (u.suspendedUntil IS NULL OR u.suspendedUntil <= :now) "
            + "ORDER BY u.username ASC")
    List<User> searchByUsername(@Param("keyword") String keyword,
                                @Param("now") LocalDateTime now,
                                Pageable pageable);
}
