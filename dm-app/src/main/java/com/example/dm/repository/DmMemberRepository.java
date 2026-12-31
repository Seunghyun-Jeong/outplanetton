package com.example.dm.repository;

import com.example.dm.entity.DmMember;
import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/*
 * 읽고 비교한 뒤 저장하지 않고 조건부 UPDATE를 쓴다. 리밸런스로 두 소비자가 같은 회원을 함께 처리해도
 * 옛 값이 새 값을 덮지 않아야 한다.
 */
public interface DmMemberRepository extends JpaRepository<DmMember, Long> {

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE DmMember m SET m.version = :version, m.username = :username, "
            + "m.profileImageUrl = :profileImageUrl, m.suspendedUntil = :suspendedUntil, "
            + "m.tokenVersion = :tokenVersion, m.withdrawalPending = :withdrawalPending "
            + "WHERE m.id = :id AND m.version < :version AND m.withdrawn = false")
    int updateIfNewer(@Param("id") Long id, @Param("version") long version, @Param("username") String username,
                       @Param("profileImageUrl") String profileImageUrl,
                       @Param("suspendedUntil") LocalDateTime suspendedUntil,
                       @Param("tokenVersion") long tokenVersion,
                       @Param("withdrawalPending") boolean withdrawalPending);

    /** 탈퇴는 버전과 무관하게 반영한다. 탈퇴 뒤에 올 수 있는 회원 상태는 없다 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE DmMember m SET m.version = :version, m.username = null, m.profileImageUrl = null, "
            + "m.suspendedUntil = null, m.withdrawalPending = false, m.withdrawn = true WHERE m.id = :id AND m.withdrawn = false")
    int withdraw(@Param("id") Long id, @Param("version") long version);
}
