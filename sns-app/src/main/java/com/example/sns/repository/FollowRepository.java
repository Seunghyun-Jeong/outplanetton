package com.example.sns.repository;

import com.example.sns.dto.FollowUserDto;
import com.example.sns.entity.Follow;
import java.time.LocalDateTime;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface FollowRepository extends JpaRepository<Follow, Long> {
    boolean existsByFollower_IdAndFollowing_Id(Long followerId, Long followingId);

    /** 내가 팔로우하는 수 (탈퇴 유예 중인 사람 제외) */
    @Query("SELECT COUNT(f) FROM Follow f JOIN f.following a "
            + "WHERE f.follower.id = :followerId AND " + PostRepository.ACTIVE_AUTHOR)
    long countByFollower_Id(@Param("followerId") Long followerId);

    /** 나를 팔로우하는 수 (탈퇴 유예 중인 사람 제외) */
    @Query("SELECT COUNT(f) FROM Follow f JOIN f.follower a "
            + "WHERE f.following.id = :followingId AND " + PostRepository.ACTIVE_AUTHOR)
    long countByFollowing_Id(@Param("followingId") Long followingId);

    /** 넣은 행 수를 돌려준다. 조회 후 저장하지 않는 이유는 PostLikeRepository.insertIgnore */
    @Modifying
    @Query(value = "INSERT IGNORE INTO follow (follower_id, following_id, followed_at) "
            + "VALUES (:followerId, :followingId, :followedAt)", nativeQuery = true)
    int insertIgnore(@Param("followerId") Long followerId, @Param("followingId") Long followingId,
                     @Param("followedAt") LocalDateTime followedAt);

    @Modifying
    @Query("DELETE FROM Follow f WHERE f.follower.id = :followerId AND f.following.id = :followingId")
    int deleteByFollowerIdAndFollowingId(@Param("followerId") Long followerId,
                                         @Param("followingId") Long followingId);


    /*
     * 팔로워 / 팔로잉 목록은 화면에 필요한 칸(id, 아이디, 프로필 사진)만 바로 꺼낸다.
     * 엔티티로 읽으면 사람마다 따로 조회되고(지연 로딩), 목록에는 엔티티로 할 일이 없다.
     * 정지, 탈퇴 유예 중인 사람과 보는 사람의 차단 관계인 사람은 쿼리에서 거른다(별칭 a는 조건 상수가 읽는다).
     * 자바에서 거르면 한 묶음이 정해진 수보다 적게 나간다.
     * 다음 묶음은 이미 보여준 마지막 사람의 (팔로우한 시각, follow id)보다 먼저 팔로우한 사람부터 읽는다.
     */

    /** 나를 팔로우하는 사람 첫 묶음 (최근에 팔로우한 순) */
    @Query("SELECT new com.example.sns.dto.FollowUserDto(a.id, a.username, a.profileImageUrl, f.followedAt, f.id) "
            + "FROM Follow f JOIN f.follower a "
            + "WHERE f.following.id = :userId AND " + PostRepository.VISIBLE_AUTHOR
            + "AND " + PostRepository.NOT_BLOCKED
            + "ORDER BY f.followedAt DESC, f.id DESC")
    Slice<FollowUserDto> findFollowers(@Param("userId") Long userId, @Param("viewerId") Long viewerId,
                                       @Param("now") LocalDateTime now,
                                       Pageable pageable);

    /** 나를 팔로우하는 사람 다음 묶음 */
    @Query("SELECT new com.example.sns.dto.FollowUserDto(a.id, a.username, a.profileImageUrl, f.followedAt, f.id) "
            + "FROM Follow f JOIN f.follower a "
            + "WHERE f.following.id = :userId AND " + PostRepository.VISIBLE_AUTHOR
            + "AND " + PostRepository.NOT_BLOCKED
            + "AND (f.followedAt < :beforeAt OR (f.followedAt = :beforeAt AND f.id < :beforeId)) "
            + "ORDER BY f.followedAt DESC, f.id DESC")
    Slice<FollowUserDto> findFollowersBefore(@Param("userId") Long userId, @Param("viewerId") Long viewerId,
                                             @Param("now") LocalDateTime now,
                                             @Param("beforeAt") LocalDateTime beforeAt,
                                             @Param("beforeId") Long beforeId, Pageable pageable);

    /** 내가 팔로우하는 사람 첫 묶음 (최근에 팔로우한 순) */
    @Query("SELECT new com.example.sns.dto.FollowUserDto(a.id, a.username, a.profileImageUrl, f.followedAt, f.id) "
            + "FROM Follow f JOIN f.following a "
            + "WHERE f.follower.id = :userId AND " + PostRepository.VISIBLE_AUTHOR
            + "AND " + PostRepository.NOT_BLOCKED
            + "ORDER BY f.followedAt DESC, f.id DESC")
    Slice<FollowUserDto> findFollowing(@Param("userId") Long userId, @Param("viewerId") Long viewerId,
                                       @Param("now") LocalDateTime now,
                                       Pageable pageable);

    /** 내가 팔로우하는 사람 다음 묶음 */
    @Query("SELECT new com.example.sns.dto.FollowUserDto(a.id, a.username, a.profileImageUrl, f.followedAt, f.id) "
            + "FROM Follow f JOIN f.following a "
            + "WHERE f.follower.id = :userId AND " + PostRepository.VISIBLE_AUTHOR
            + "AND " + PostRepository.NOT_BLOCKED
            + "AND (f.followedAt < :beforeAt OR (f.followedAt = :beforeAt AND f.id < :beforeId)) "
            + "ORDER BY f.followedAt DESC, f.id DESC")
    Slice<FollowUserDto> findFollowingBefore(@Param("userId") Long userId, @Param("viewerId") Long viewerId,
                                             @Param("now") LocalDateTime now,
                                             @Param("beforeAt") LocalDateTime beforeAt,
                                             @Param("beforeId") Long beforeId, Pageable pageable);
}
