package com.example.sns.repository;

import com.example.sns.entity.Post;
import com.example.sns.entity.PostLike;
import com.example.sns.entity.User;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PostLikeRepository extends JpaRepository<PostLike, Long> {
    Optional<PostLike> findByPostAndUser(Post post, User user);
    boolean existsByPostAndUser(Post post, User user);
    long countByPost(Post post);

    /** 여러 게시글의 좋아요 수를 한 번에 조회 → [postId, count] */
    @Query("SELECT pl.post.id, COUNT(pl) FROM PostLike pl "
            + "WHERE pl.post.id IN :postIds GROUP BY pl.post.id")
    List<Object[]> countByPostIds(@Param("postIds") Collection<Long> postIds);

    /** 내가 좋아요를 누른 게시글 id 들을 한 번에 조회 */
    @Query("SELECT pl.post.id FROM PostLike pl "
            + "WHERE pl.user.id = :userId AND pl.post.id IN :postIds")
    List<Long> findLikedPostIds(@Param("userId") Long userId,
                                @Param("postIds") Collection<Long> postIds);

    /*
     * 추천 후보를 고르는 쿼리. 좋아요는 같은 사람, 같은 글에 행이 둘 이상일 수 있어(유니크 제약 없음)
     * 행 수가 아니라 사람 수, 글 수로 센다.
     */

    /** 내가 최근에 좋아요한 글 */
    @Query("SELECT pl.post.id FROM PostLike pl WHERE pl.user.id = :userId "
            + "GROUP BY pl.post.id ORDER BY MAX(pl.likedAt) DESC, pl.post.id DESC")
    List<Long> findRecentLikedPostIds(@Param("userId") Long userId, Pageable pageable);

    /** 이 글들을 좋아요한 다른 사람, 겹치는 글이 많은 순 */
    @Query("SELECT pl.user.id FROM PostLike pl WHERE pl.post.id IN :postIds AND pl.user.id <> :userId "
            + "GROUP BY pl.user.id ORDER BY COUNT(DISTINCT pl.post.id) DESC, pl.user.id DESC")
    List<Long> findSimilarUserIds(@Param("userId") Long userId,
                                  @Param("postIds") Collection<Long> postIds,
                                  Pageable pageable);

    /** 인기글: since 이후에 좋아요한 사람이 많은 순 */
    @Query("SELECT pl.post.id FROM PostLike pl WHERE pl.likedAt >= :since "
            + "GROUP BY pl.post.id ORDER BY COUNT(DISTINCT pl.user.id) DESC, pl.post.id DESC")
    List<Long> findPopularPostIds(@Param("since") LocalDateTime since, Pageable pageable);
}
