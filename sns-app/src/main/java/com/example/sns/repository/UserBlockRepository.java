package com.example.sns.repository;

import com.example.sns.dto.FollowUserDto;
import com.example.sns.entity.UserBlock;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserBlockRepository extends JpaRepository<UserBlock, Long> {
    boolean existsByBlocker_IdAndBlocked_Id(Long blockerId, Long blockedId);

    /** 이미 차단했으면 아무것도 하지 않는다. 조회 후 저장하지 않는 이유는 PostLikeRepository.insertIgnore */
    @Modifying
    @Query(value = "INSERT IGNORE INTO user_block (blocker_id, blocked_id, blocked_at) "
            + "VALUES (:blockerId, :blockedId, :blockedAt)", nativeQuery = true)
    int insertIgnore(@Param("blockerId") Long blockerId, @Param("blockedId") Long blockedId,
                     @Param("blockedAt") LocalDateTime blockedAt);

    @Modifying
    @Query("DELETE FROM UserBlock b WHERE b.blocker.id = :blockerId AND b.blocked.id = :blockedId")
    int deleteByBlockerIdAndBlockedId(@Param("blockerId") Long blockerId, @Param("blockedId") Long blockedId);

    /*
     * 탈퇴 정리. 두 방향을 OR 하나로 지우면 MySQL이 인덱스를 못 쓰고 전체 행을 잠글 수 있어 나눈다.
     */

    @Modifying
    @Query("DELETE FROM UserBlock b WHERE b.blocker.id = :userId")
    void deleteByBlockerId(@Param("userId") Long userId);

    @Modifying
    @Query("DELETE FROM UserBlock b WHERE b.blocked.id = :userId")
    void deleteByBlockedId(@Param("userId") Long userId);

    /** otherIds 중 userId와 어느 방향이든 차단 관계인 사람. 서로 차단했으면 같은 id가 두 번 나온다 */
    @Query("SELECT CASE WHEN b.blocker.id = :userId THEN b.blocked.id ELSE b.blocker.id END FROM UserBlock b "
            + "WHERE (b.blocker.id = :userId AND b.blocked.id IN :otherIds) "
            + "OR (b.blocked.id = :userId AND b.blocker.id IN :otherIds)")
    List<Long> findBlockedAmong(@Param("userId") Long userId, @Param("otherIds") Collection<Long> otherIds);

    /*
     * 차단 목록은 팔로워 목록과 같은 모양(FollowUserDto)으로 내려 화면의 목록 모달을 같이 쓴다.
     * followedAt, followId 자리에는 차단한 시각과 차단 행의 id가 들어간다.
     * 정지된 사람도 해제할 수 있어야 하므로 거르지 않는다. 탈퇴 유예 중인 사람은 없는 회원이라 뺀다.
     */

    /** 내가 차단한 사람 첫 페이지 (최근에 차단한 순) */
    @Query("SELECT new com.example.sns.dto.FollowUserDto(a.id, a.username, a.profileImageUrl, b.blockedAt, b.id) "
            + "FROM UserBlock b JOIN b.blocked a WHERE b.blocker.id = :userId AND " + PostRepository.ACTIVE_AUTHOR
            + "ORDER BY b.blockedAt DESC, b.id DESC")
    Slice<FollowUserDto> findBlocks(@Param("userId") Long userId, Pageable pageable);

    /** 내가 차단한 사람 다음 페이지 */
    @Query("SELECT new com.example.sns.dto.FollowUserDto(a.id, a.username, a.profileImageUrl, b.blockedAt, b.id) "
            + "FROM UserBlock b JOIN b.blocked a WHERE b.blocker.id = :userId AND " + PostRepository.ACTIVE_AUTHOR
            + "AND (b.blockedAt < :beforeAt OR (b.blockedAt = :beforeAt AND b.id < :beforeId)) "
            + "ORDER BY b.blockedAt DESC, b.id DESC")
    Slice<FollowUserDto> findBlocksBefore(@Param("userId") Long userId,
                                          @Param("beforeAt") LocalDateTime beforeAt,
                                          @Param("beforeId") Long beforeId, Pageable pageable);
}
