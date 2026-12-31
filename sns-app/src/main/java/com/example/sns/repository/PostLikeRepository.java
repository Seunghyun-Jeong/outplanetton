package com.example.sns.repository;

import com.example.sns.entity.Post;
import com.example.sns.entity.PostLike;
import com.example.sns.entity.User;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PostLikeRepository extends JpaRepository<PostLike, Long> {
    boolean existsByPostAndUser(Post post, User user);

    /** 좋아요 수는 탈퇴 유예 중인 사람의 것을 뺀다 */
    @Query("SELECT COUNT(pl) FROM PostLike pl JOIN pl.user a WHERE pl.post = :post AND " + PostRepository.ACTIVE_AUTHOR)
    long countByPost(@Param("post") Post post);

    /*
     * 조회한 뒤 저장하면 동시 요청이 둘 다 "없음"을 보고 저장하므로, 유니크 제약에 맡겨 한 번에 넣고 넣은 행 수를 돌려받는다.
     * 저장한 뒤 DataIntegrityViolationException을 잡지 않는 이유: open-in-view라 요청 안에서 같은 Hibernate 세션을 다시 쓰게 되고
     * 충돌마다 오류 로그가 남는다. ON DUPLICATE KEY UPDATE는 Connector/J 기본값(useAffectedRows=false)에서 새 행과 기존 행이
     * 둘 다 1일 수 있어 구분하지 못한다.
     * INSERT IGNORE는 외래 키 오류도 무시해서, 글을 확인한 직후 글이 지워지면 저장 없이 성공으로 응답하는 것은 감수한다.
     */
    @Modifying
    @Query(value = "INSERT IGNORE INTO post_like (user_id, post_id, liked_at) VALUES (:userId, :postId, :likedAt)",
            nativeQuery = true)
    int insertIgnore(@Param("userId") Long userId, @Param("postId") Long postId,
                     @Param("likedAt") LocalDateTime likedAt);

    @Modifying
    @Query("DELETE FROM PostLike pl WHERE pl.user.id = :userId AND pl.post.id = :postId")
    int deleteByUserIdAndPostId(@Param("userId") Long userId, @Param("postId") Long postId);

    /** 여러 게시글의 좋아요 수를 한 번에 조회 → [postId, count] */
    @Query("SELECT pl.post.id, COUNT(pl) FROM PostLike pl JOIN pl.user a "
            + "WHERE pl.post.id IN :postIds AND " + PostRepository.ACTIVE_AUTHOR + "GROUP BY pl.post.id")
    List<Object[]> countByPostIds(@Param("postIds") Collection<Long> postIds);

    /** 내가 좋아요를 누른 게시글 id 들을 한 번에 조회 */
    @Query("SELECT pl.post.id FROM PostLike pl "
            + "WHERE pl.user.id = :userId AND pl.post.id IN :postIds")
    List<Long> findLikedPostIds(@Param("userId") Long userId,
                                @Param("postIds") Collection<Long> postIds);

    /* 추천 후보를 고르는 쿼리. 같은 사람, 같은 글의 좋아요는 한 행(uk_post_like_user_post)이라 행 수가 곧 사람 수, 글 수다. */

    /** 내가 최근에 좋아요한 글 */
    @Query("SELECT pl.post.id FROM PostLike pl WHERE pl.user.id = :userId "
            + "ORDER BY pl.likedAt DESC, pl.post.id DESC")
    List<Long> findRecentLikedPostIds(@Param("userId") Long userId, Pageable pageable);

    /** 이 글들을 좋아요한 다른 사람, 겹치는 글이 많은 순 */
    @Query("SELECT pl.user.id FROM PostLike pl WHERE pl.post.id IN :postIds AND pl.user.id <> :userId "
            + "GROUP BY pl.user.id ORDER BY COUNT(pl.post.id) DESC, pl.user.id DESC")
    List<Long> findSimilarUserIds(@Param("userId") Long userId,
                                  @Param("postIds") Collection<Long> postIds,
                                  Pageable pageable);

    /** 인기글: since 이후에 좋아요한 사람이 많은 순 */
    @Query("SELECT pl.post.id FROM PostLike pl WHERE pl.likedAt >= :since "
            + "GROUP BY pl.post.id ORDER BY COUNT(pl.user.id) DESC, pl.post.id DESC")
    List<Long> findPopularPostIds(@Param("since") LocalDateTime since, Pageable pageable);
}
