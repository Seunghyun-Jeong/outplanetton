package com.example.sns.repository;

import com.example.sns.entity.Post;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PostRepository extends JpaRepository<Post, Long> {
    @Query("SELECT p.id FROM Post p WHERE p.author.id = :authorId")
    List<Long> findIdsByAuthorId(@Param("authorId") Long authorId);

    /*
     * 피드 세 종류(전체, 팔로잉, 해시태그)는 모두 최신순으로 한 번에 정해진 수만큼 끊어 읽는다.
     * 다음 묶음은 페이지 번호(OFFSET)가 아니라 이미 보여준 마지막 글의 (작성 시각, id)보다 먼저 쓴 글부터 읽는다.
     * 보는 사이 새 글이 올라와도 밀려서 같은 글이 다시 나오지 않고, 뒤로 갈수록 건너뛸 행이 늘지도 않는다.
     * 작성자는 함께 조회(fetch join)하고, 정지된 유저의 글은 DB에서 거른다.
     * 세 종류가 같은 조건과 순서를 써야 하므로 그 부분은 아래 상수 한 곳에서 가져다 쓴다.
     */

    /** 정지되지 않은 작성자의 글만 */
    String VISIBLE_AUTHOR = "(a.suspendedUntil IS NULL OR a.suspendedUntil <= :now) ";

    /** 이미 보여준 마지막 글보다 먼저 쓴 글 */
    String BEFORE_CURSOR = "AND (p.createdAt < :beforeAt OR (p.createdAt = :beforeAt AND p.id < :beforeId)) ";

    /** 화면 맨 위 글보다 나중에 쓴 글 (새 글 확인용) */
    String AFTER_CURSOR = "AND (p.createdAt > :afterAt OR (p.createdAt = :afterAt AND p.id > :afterId)) ";

    /** 최신순. 작성 시각이 같으면 id로 순서를 하나로 정한다 */
    String NEWEST_FIRST = "ORDER BY p.createdAt DESC, p.id DESC";

    /** 내 글과 내가 팔로우한 사람의 글. 팔로우 목록을 자바로 가져와 IN에 넣지 않고 서브쿼리로 DB에 맡긴다 */
    String FOLLOWING_AUTHORS = "(a.id = :userId OR a.id IN "
            + "(SELECT f.following.id FROM Follow f WHERE f.follower.id = :userId)) ";

    /** 한 사람이 쓴 글 (프로필) */
    String AUTHORED = "a.id = :authorId ";

    /** 해시태그가 달린 글 */
    String TAGGED = "p.id IN (SELECT ph.post.id FROM PostHashtag ph WHERE ph.hashtag.name = :tag) ";

    /** 전체 피드 첫 묶음 */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE " + VISIBLE_AUTHOR + NEWEST_FIRST)
    Slice<Post> findFeed(@Param("now") LocalDateTime now, Pageable pageable);

    /** 전체 피드 다음 묶음 */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE " + VISIBLE_AUTHOR + BEFORE_CURSOR + NEWEST_FIRST)
    Slice<Post> findFeedBefore(@Param("now") LocalDateTime now,
                               @Param("beforeAt") LocalDateTime beforeAt,
                               @Param("beforeId") Long beforeId,
                               Pageable pageable);

    /** 팔로잉 피드 첫 묶음 (내 글 포함) */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE " + FOLLOWING_AUTHORS
            + "AND " + VISIBLE_AUTHOR + NEWEST_FIRST)
    Slice<Post> findFollowingFeed(@Param("userId") Long userId,
                                  @Param("now") LocalDateTime now,
                                  Pageable pageable);

    /** 팔로잉 피드 다음 묶음 */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE " + FOLLOWING_AUTHORS
            + "AND " + VISIBLE_AUTHOR + BEFORE_CURSOR + NEWEST_FIRST)
    Slice<Post> findFollowingFeedBefore(@Param("userId") Long userId,
                                        @Param("now") LocalDateTime now,
                                        @Param("beforeAt") LocalDateTime beforeAt,
                                        @Param("beforeId") Long beforeId,
                                        Pageable pageable);

    /** 해시태그 피드 첫 묶음 */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE " + TAGGED
            + "AND " + VISIBLE_AUTHOR + NEWEST_FIRST)
    Slice<Post> findFeedByTag(@Param("tag") String tag,
                              @Param("now") LocalDateTime now,
                              Pageable pageable);

    /** 해시태그 피드 다음 묶음 */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE " + TAGGED
            + "AND " + VISIBLE_AUTHOR + BEFORE_CURSOR + NEWEST_FIRST)
    Slice<Post> findFeedByTagBefore(@Param("tag") String tag,
                                    @Param("now") LocalDateTime now,
                                    @Param("beforeAt") LocalDateTime beforeAt,
                                    @Param("beforeId") Long beforeId,
                                    Pageable pageable);

    /** 프로필 첫 묶음 */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE " + AUTHORED
            + "AND " + VISIBLE_AUTHOR + NEWEST_FIRST)
    Slice<Post> findAuthorFeed(@Param("authorId") Long authorId,
                               @Param("now") LocalDateTime now,
                               Pageable pageable);

    /** 프로필 다음 묶음 */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE " + AUTHORED
            + "AND " + VISIBLE_AUTHOR + BEFORE_CURSOR + NEWEST_FIRST)
    Slice<Post> findAuthorFeedBefore(@Param("authorId") Long authorId,
                                     @Param("now") LocalDateTime now,
                                     @Param("beforeAt") LocalDateTime beforeAt,
                                     @Param("beforeId") Long beforeId,
                                     Pageable pageable);

    /** 프로필의 게시물 수. 목록을 끊어 읽으므로 목록 길이로는 셀 수 없다 */
    long countByAuthor_Id(Long authorId);

    /*
     * 새 글 확인. 있는지만 알면 되므로 개수를 세지 않고 한 행(Pageable 1개)만 찾으면 멈춘다.
     * 전체 피드는 가장 최근 글을 기억해 두고 비교하므로 여기 없다(LatestFeedPost).
     */

    /** 팔로잉 피드에 화면 맨 위 글보다 나중에 쓴 글이 있는지 */
    @Query("SELECT p.id FROM Post p JOIN p.author a WHERE " + FOLLOWING_AUTHORS
            + "AND " + VISIBLE_AUTHOR + AFTER_CURSOR)
    List<Long> findFollowingFeedAfter(@Param("userId") Long userId,
                                      @Param("now") LocalDateTime now,
                                      @Param("afterAt") LocalDateTime afterAt,
                                      @Param("afterId") Long afterId,
                                      Pageable pageable);

    /** 해시태그 피드에 화면 맨 위 글보다 나중에 쓴 글이 있는지 */
    @Query("SELECT p.id FROM Post p JOIN p.author a WHERE " + TAGGED
            + "AND " + VISIBLE_AUTHOR + AFTER_CURSOR)
    List<Long> findFeedByTagAfter(@Param("tag") String tag,
                                  @Param("now") LocalDateTime now,
                                  @Param("afterAt") LocalDateTime afterAt,
                                  @Param("afterId") Long afterId,
                                  Pageable pageable);

    /** 게시글 상세 (작성자 fetch join) */
    @Query("SELECT p FROM Post p JOIN FETCH p.author WHERE p.id = :postId")
    Optional<Post> findByIdWithAuthor(@Param("postId") Long postId);

    /** 프로필 피드 (작성자 fetch join) */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a "
            + "WHERE a.id = :userId ORDER BY p.createdAt DESC")
    List<Post> findByAuthorIdWithAuthor(@Param("userId") Long userId);
}
