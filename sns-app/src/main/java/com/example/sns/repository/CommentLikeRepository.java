package com.example.sns.repository;

import com.example.sns.entity.Comment;
import com.example.sns.entity.CommentLike;
import com.example.sns.entity.User;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CommentLikeRepository extends JpaRepository<CommentLike, Long> {
    boolean existsByCommentAndUser(Comment comment, User user);

    /** 좋아요 수는 탈퇴 유예 중인 사람의 것을 뺀다 */
    @Query("SELECT COUNT(cl) FROM CommentLike cl JOIN cl.user a "
            + "WHERE cl.comment = :comment AND " + PostRepository.ACTIVE_AUTHOR)
    long countByComment(@Param("comment") Comment comment);

    /** 조회한 뒤 저장하지 않고 INSERT IGNORE를 쓰는 이유는 PostLikeRepository.insertIgnore와 같다 */
    @Modifying
    @Query(value = "INSERT IGNORE INTO comment_like (user_id, comment_id, liked_at) VALUES (:userId, :commentId, :likedAt)",
            nativeQuery = true)
    void insertIgnore(@Param("userId") Long userId, @Param("commentId") Long commentId,
                      @Param("likedAt") LocalDateTime likedAt);

    @Modifying
    @Query("DELETE FROM CommentLike cl WHERE cl.user.id = :userId AND cl.comment.id = :commentId")
    void deleteByUserIdAndCommentId(@Param("userId") Long userId, @Param("commentId") Long commentId);

    /**
     * 댓글들의 좋아요 수를 한 번에 센다.
     * 댓글마다 세면 댓글 수만큼 쿼리가 나가는데, 답글이 붙으면서 그 수가 더 늘었다.
     */
    @Query("SELECT cl.comment.id, COUNT(cl) FROM CommentLike cl JOIN cl.user a "
            + "WHERE cl.comment.id IN :commentIds AND " + PostRepository.ACTIVE_AUTHOR + "GROUP BY cl.comment.id")
    List<Object[]> countByCommentIds(@Param("commentIds") Collection<Long> commentIds);

    /** 이 사람이 좋아요를 누른 댓글의 id만 추린다 */
    @Query("SELECT cl.comment.id FROM CommentLike cl "
            + "WHERE cl.user.id = :userId AND cl.comment.id IN :commentIds")
    List<Long> findLikedCommentIds(@Param("userId") Long userId,
                                   @Param("commentIds") Collection<Long> commentIds);
}
