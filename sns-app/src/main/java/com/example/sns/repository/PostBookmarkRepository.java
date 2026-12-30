package com.example.sns.repository;

import com.example.sns.entity.PostBookmark;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PostBookmarkRepository extends JpaRepository<PostBookmark, Long> {

    /** 내 저장 목록에 보일 것. 정지되었거나 차단 관계인 사람의 글은 기록을 남긴 채 거른다 */
    String MY_VISIBLE = "SELECT b FROM PostBookmark b JOIN FETCH b.post p JOIN FETCH p.author a "
            + "WHERE b.user.id = :viewerId AND " + PostRepository.VISIBLE_AUTHOR + "AND " + PostRepository.NOT_BLOCKED;

    /** 최근에 저장한 순. 글의 작성 시각이 아니라 저장 기록의 (저장한 시각, id)다 */
    String LAST_SAVED_FIRST = "ORDER BY b.savedAt DESC, b.id DESC";

    /** 넣는 방식과 INSERT IGNORE를 쓰는 이유는 PostLikeRepository.insertIgnore와 같다 */
    @Modifying
    @Query(value = "INSERT IGNORE INTO post_bookmark (user_id, post_id, saved_at) VALUES (:userId, :postId, :savedAt)",
            nativeQuery = true)
    int insertIgnore(@Param("userId") Long userId, @Param("postId") Long postId,
                     @Param("savedAt") LocalDateTime savedAt);

    @Modifying
    @Query("DELETE FROM PostBookmark b WHERE b.user.id = :userId AND b.post.id = :postId")
    int deleteByUserIdAndPostId(@Param("userId") Long userId, @Param("postId") Long postId);

    boolean existsByUser_IdAndPost_Id(Long userId, Long postId);

    /** 내가 저장한 게시글 id 들을 한 번에 조회 */
    @Query("SELECT b.post.id FROM PostBookmark b WHERE b.user.id = :userId AND b.post.id IN :postIds")
    List<Long> findBookmarkedPostIds(@Param("userId") Long userId, @Param("postIds") Collection<Long> postIds);

    @Query(MY_VISIBLE + LAST_SAVED_FIRST)
    Slice<PostBookmark> findSaved(@Param("viewerId") Long viewerId,
                                  @Param("now") LocalDateTime now,
                                  Pageable pageable);

    @Query(MY_VISIBLE
            + "AND (b.savedAt < :beforeSavedAt OR (b.savedAt = :beforeSavedAt AND b.id < :beforeId)) "
            + LAST_SAVED_FIRST)
    Slice<PostBookmark> findSavedBefore(@Param("viewerId") Long viewerId,
                                        @Param("now") LocalDateTime now,
                                        @Param("beforeSavedAt") LocalDateTime beforeSavedAt,
                                        @Param("beforeId") Long beforeId,
                                        Pageable pageable);
}
