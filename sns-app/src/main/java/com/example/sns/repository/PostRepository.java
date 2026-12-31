package com.example.sns.repository;

import com.example.messages.web.NotFoundException;
import com.example.sns.dto.FeedCursor;
import com.example.sns.entity.Post;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PostRepository extends JpaRepository<Post, Long> {
    /** 없는 글의 404. 차단 관계인 사람의 글도 같은 응답이어야 해서 한 곳에 둔다 */
    static NotFoundException notFound() {
        return new NotFoundException("게시글을 찾을 수 없습니다.");
    }

    default Post require(Long postId) {
        return findById(postId).orElseThrow(PostRepository::notFound);
    }

    @Query("SELECT p.id FROM Post p WHERE p.author.id = :authorId")
    List<Long> findIdsByAuthorId(@Param("authorId") Long authorId);

    @Query("SELECT p.imageUrl FROM Post p WHERE p.author.id = :authorId")
    List<String> findImageUrlsByAuthorId(@Param("authorId") Long authorId);

    /*
     * 피드 세 종류(전체, 팔로잉, 해시태그)는 모두 최신순으로 한 번에 정해진 수만큼 끊어 읽는다.
     * 다음 묶음은 페이지 번호(OFFSET)가 아니라 이미 보여준 마지막 글의 (작성 시각, id)보다 먼저 쓴 글부터 읽는다.
     * 보는 사이 새 글이 올라와도 밀려서 같은 글이 다시 나오지 않고, 뒤로 갈수록 건너뛸 행이 늘지도 않는다.
     * 작성자는 함께 조회(fetch join)하고, 정지된 유저의 글은 DB에서 거른다.
     * 세 종류가 같은 조건과 순서를 써야 하므로 그 부분은 아래 상수 한 곳에서 가져다 쓴다.
     */

    /** 탈퇴 유예 중이 아닌 회원(별칭 a). 정지된 사람은 가린 채 보여 주거나 세는 곳(댓글, 좋아요 수, 팔로우 수)에서 쓴다 */
    String ACTIVE_AUTHOR = "a.withdrawalRequestedAt IS NULL ";

    /** 정지 중도 탈퇴 유예 중도 아닌 작성자만 */
    String VISIBLE_AUTHOR = "(a.suspendedUntil IS NULL OR a.suspendedUntil <= :now) AND " + ACTIVE_AUTHOR;

    /**
     * 보는 사람(:viewerId)과 작성자(별칭 a)가 어느 방향이든 차단 관계가 아닌 것. 비로그인(null)은 아무것도 거르지 않는다.
     * 게시글, 댓글, 회원 목록 쿼리가 같이 쓴다. 두 방향을 OR로 묶지 않는 것은 각각 유니크 인덱스를 타게 하려는 것이다.
     */
    String NOT_BLOCKED = "NOT EXISTS (SELECT byViewer.id FROM UserBlock byViewer "
            + "WHERE byViewer.blocker.id = :viewerId AND byViewer.blocked.id = a.id) "
            + "AND NOT EXISTS (SELECT ofViewer.id FROM UserBlock ofViewer "
            + "WHERE ofViewer.blocker.id = a.id AND ofViewer.blocked.id = :viewerId) ";

    /** 이미 보여준 마지막 글보다 먼저 쓴 글 */
    String BEFORE_CURSOR = "AND (p.createdAt < :beforeAt OR (p.createdAt = :beforeAt AND p.id < :beforeId)) ";

    /** 화면 맨 위 글보다 나중에 쓴 글 (새 글 확인용) */
    String AFTER_CURSOR = "AND (p.createdAt > :afterAt OR (p.createdAt = :afterAt AND p.id > :afterId)) ";

    /** 최신순. 작성 시각이 같으면 id로 순서를 하나로 정한다 */
    String NEWEST_FIRST = "ORDER BY p.createdAt DESC, p.id DESC";

    /** 한 사람이 쓴 글 (프로필, 팔로잉의 내 글) */
    String AUTHORED = "a.id = :authorId ";

    /** 해시태그 중 하나라도 달린 글. 여럿 달려 있어도 한 번만 나온다 */
    String TAGGED = "p.id IN (SELECT ph.post.id FROM PostHashtag ph WHERE ph.hashtag.name IN :tags) ";

    /**
     * 추천할 수 있는 글. 내 글, 이미 좋아요한 글, 팔로우한 사람의 글, 정지와 탈퇴 유예 중인 작성자와 차단 관계인 사람의 글은 뺀다.
     * 상한으로 자른 뒤에 거르면 후보가 비어 버리므로(함께 좋아요는 이미 좋아요한 글이 위에 몰린다) 통로 쿼리 안에서 거른다.
     * 인기글과 최신 글은 id를 먼저 읽고 findRecommendableIds로 거른다.
     */
    String RECOMMENDABLE = "a.id <> :viewerId AND " + VISIBLE_AUTHOR + "AND " + NOT_BLOCKED
            + "AND a.id NOT IN (SELECT f.following.id FROM Follow f WHERE f.follower.id = :viewerId) "
            + "AND NOT EXISTS (SELECT mine.id FROM PostLike mine WHERE mine.user.id = :viewerId AND mine.post = p) ";

    /** 팔로우한 사람의 글. 팔로우에서 시작해야 MySQL이 팔로우, 회원, 그 사람의 글 순서로 읽는다 */
    String FOLLOWED_POSTS = "FROM Follow f JOIN f.following a JOIN Post p ON p.author = a "
            + "WHERE f.follower.id = :userId AND " + VISIBLE_AUTHOR;

    /** 내 글 (:authorId가 나) */
    String OWN_POSTS = "FROM Post p JOIN p.author a WHERE " + AUTHORED + "AND " + VISIBLE_AUTHOR;

    String SELECT_CURSOR = "SELECT new com.example.sns.dto.FeedCursor(p.createdAt, p.id) ";

    /** 함께 좋아요 후보: 비슷한 사람들이 최근에 좋아요한 글, 좋아요한 사람이 많은 순 */
    @Query("SELECT p.id FROM PostLike pl JOIN pl.post p JOIN p.author a "
            + "WHERE pl.user.id IN :similarUserIds AND pl.likedAt >= :since AND " + RECOMMENDABLE
            + "GROUP BY p.id ORDER BY COUNT(pl.user.id) DESC, p.id DESC")
    List<Long> findRecommendedByLikers(@Param("viewerId") Long viewerId,
                                       @Param("similarUserIds") Collection<Long> similarUserIds,
                                       @Param("since") LocalDateTime since,
                                       @Param("now") LocalDateTime now,
                                       Pageable pageable);

    /** 해시태그 후보: 겹치는 태그가 많은 순, 같으면 최신순 */
    @Query("SELECT p.id FROM PostHashtag ph JOIN ph.post p JOIN p.author a "
            + "WHERE ph.hashtag.id IN :tagIds AND p.createdAt >= :since AND " + RECOMMENDABLE
            + "GROUP BY p.id, p.createdAt ORDER BY COUNT(ph) DESC, p.createdAt DESC, p.id DESC")
    List<Long> findRecommendedByTags(@Param("viewerId") Long viewerId,
                                     @Param("tagIds") Collection<Long> tagIds,
                                     @Param("since") LocalDateTime since,
                                     @Param("now") LocalDateTime now,
                                     Pageable pageable);

    /** 누구에게나 같은 후보(인기글, 최신 글)에서 이 사람에게 추천할 수 있는 것만 남긴다. 순서는 부르는 쪽이 지킨다 */
    @Query("SELECT p.id FROM Post p JOIN p.author a WHERE p.id IN :postIds AND " + RECOMMENDABLE)
    List<Long> findRecommendableIds(@Param("viewerId") Long viewerId,
                                    @Param("postIds") Collection<Long> postIds,
                                    @Param("now") LocalDateTime now);

    /**
     * 후보가 모자랄 때 뒤를 채우는 최신 글. 거르는 일은 findRecommendableIds가 한다.
     * 정지된 작성자까지 여기서 거르려고 회원과 조인하면 MySQL이 회원부터 읽어 전체 글을 훑는다
     * (글 20만 건에서 106ms, 조인 없이 0.16ms).
     */
    @Query("SELECT p.id FROM Post p " + NEWEST_FIRST)
    List<Long> findLatestIds(Pageable pageable);

    /*
     * 팔로잉 피드와 홈에 섞을 팔로잉 글. 팔로우한 사람의 글과 내 글을 나눠 읽고 FollowingPosts가 합친다.
     * 내 글 OR 팔로우 한 쿼리로 읽으면 글이 적은 사람은 글 인덱스를 끝까지 훑는다
     * (MySQL 8.4, 글 20만 건에서 첫 페이지가 최대 327ms, 나눠 읽으면 0.1ms 미만).
     * 대신 5,000명을 팔로우한 사람은 약 1ms에서 약 19ms가 된다.
     */

    @Query(SELECT_CURSOR + FOLLOWED_POSTS + NEWEST_FIRST)
    List<FeedCursor> findFollowedPosts(@Param("userId") Long userId,
                                       @Param("now") LocalDateTime now,
                                       Pageable pageable);

    @Query(SELECT_CURSOR + FOLLOWED_POSTS + BEFORE_CURSOR + NEWEST_FIRST)
    List<FeedCursor> findFollowedPostsBefore(@Param("userId") Long userId,
                                             @Param("now") LocalDateTime now,
                                             @Param("beforeAt") LocalDateTime beforeAt,
                                             @Param("beforeId") Long beforeId,
                                             Pageable pageable);

    @Query("SELECT p.id " + FOLLOWED_POSTS + AFTER_CURSOR)
    List<Long> findFollowedPostsAfter(@Param("userId") Long userId,
                                      @Param("now") LocalDateTime now,
                                      @Param("afterAt") LocalDateTime afterAt,
                                      @Param("afterId") Long afterId,
                                      Pageable pageable);

    @Query(SELECT_CURSOR + OWN_POSTS + NEWEST_FIRST)
    List<FeedCursor> findOwnPosts(@Param("authorId") Long authorId,
                                  @Param("now") LocalDateTime now,
                                  Pageable pageable);

    @Query(SELECT_CURSOR + OWN_POSTS + BEFORE_CURSOR + NEWEST_FIRST)
    List<FeedCursor> findOwnPostsBefore(@Param("authorId") Long authorId,
                                        @Param("now") LocalDateTime now,
                                        @Param("beforeAt") LocalDateTime beforeAt,
                                        @Param("beforeId") Long beforeId,
                                        Pageable pageable);

    @Query("SELECT p.id " + OWN_POSTS + AFTER_CURSOR)
    List<Long> findOwnPostsAfter(@Param("authorId") Long authorId,
                                 @Param("now") LocalDateTime now,
                                 @Param("afterAt") LocalDateTime afterAt,
                                 @Param("afterId") Long afterId,
                                 Pageable pageable);

    /** 글 id 목록(저장해 둔 홈과 검색 목록, 팔로잉 피드)의 한 페이지. 순서는 부르는 쪽이 목록대로 맞춘다 */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE p.id IN :postIds AND " + VISIBLE_AUTHOR
            + "AND " + NOT_BLOCKED)
    List<Post> findVisibleByIds(@Param("postIds") Collection<Long> postIds, @Param("viewerId") Long viewerId,
                                @Param("now") LocalDateTime now);

    /** 전체 피드 첫 묶음 */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE " + VISIBLE_AUTHOR + "AND " + NOT_BLOCKED + NEWEST_FIRST)
    Slice<Post> findFeed(@Param("viewerId") Long viewerId,
                         @Param("now") LocalDateTime now, Pageable pageable);

    /** 전체 피드 다음 묶음 */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE " + VISIBLE_AUTHOR
            + "AND " + NOT_BLOCKED + BEFORE_CURSOR + NEWEST_FIRST)
    Slice<Post> findFeedBefore(@Param("viewerId") Long viewerId,
                               @Param("now") LocalDateTime now,
                               @Param("beforeAt") LocalDateTime beforeAt,
                               @Param("beforeId") Long beforeId,
                               Pageable pageable);

    /** 해시태그 피드와 검색 결과의 첫 묶음 */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE " + TAGGED
            + "AND " + VISIBLE_AUTHOR + "AND " + NOT_BLOCKED + NEWEST_FIRST)
    Slice<Post> findFeedByTags(@Param("tags") Collection<String> tags,
                               @Param("viewerId") Long viewerId,
                               @Param("now") LocalDateTime now,
                               Pageable pageable);

    /** 해시태그 피드와 검색 결과의 다음 묶음 */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE " + TAGGED
            + "AND " + VISIBLE_AUTHOR
            + "AND " + NOT_BLOCKED + BEFORE_CURSOR + NEWEST_FIRST)
    Slice<Post> findFeedByTagsBefore(@Param("tags") Collection<String> tags,
                                     @Param("viewerId") Long viewerId,
                                     @Param("now") LocalDateTime now,
                                     @Param("beforeAt") LocalDateTime beforeAt,
                                     @Param("beforeId") Long beforeId,
                                     Pageable pageable);

    /** 프로필 첫 묶음 */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE " + AUTHORED
            + "AND " + VISIBLE_AUTHOR + "AND " + NOT_BLOCKED + NEWEST_FIRST)
    Slice<Post> findAuthorFeed(@Param("authorId") Long authorId,
                               @Param("viewerId") Long viewerId,
                               @Param("now") LocalDateTime now,
                               Pageable pageable);

    /** 프로필 다음 묶음 */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a WHERE " + AUTHORED
            + "AND " + VISIBLE_AUTHOR
            + "AND " + NOT_BLOCKED + BEFORE_CURSOR + NEWEST_FIRST)
    Slice<Post> findAuthorFeedBefore(@Param("authorId") Long authorId,
                                     @Param("viewerId") Long viewerId,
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

    /** 해시태그 피드에 화면 맨 위 글보다 나중에 쓴 글이 있는지 */
    @Query("SELECT p.id FROM Post p JOIN p.author a WHERE " + TAGGED
            + "AND " + VISIBLE_AUTHOR + "AND " + NOT_BLOCKED + AFTER_CURSOR)
    List<Long> findFeedByTagAfter(@Param("tags") Collection<String> tags,
                                  @Param("viewerId") Long viewerId,
                                  @Param("now") LocalDateTime now,
                                  @Param("afterAt") LocalDateTime afterAt,
                                  @Param("afterId") Long afterId,
                                  Pageable pageable);

    /** 게시글 상세 (작성자 fetch join) */
    @Query("SELECT p FROM Post p JOIN FETCH p.author WHERE p.id = :postId")
    Optional<Post> findByIdWithAuthor(@Param("postId") Long postId);

    /** 관리자가 보는 "그 회원이 쓴 글" 화면 (작성자 fetch join) */
    @Query("SELECT p FROM Post p JOIN FETCH p.author a "
            + "WHERE a.id = :userId " + NEWEST_FIRST)
    List<Post> findByAuthorIdWithAuthor(@Param("userId") Long userId);
}
