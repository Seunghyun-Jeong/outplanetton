package com.example.notification.repository;

import com.example.messages.notification.NotificationType;
import com.example.notification.entity.Notification;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    /** 최근 알림 목록 */
    @Query("SELECT n FROM Notification n "
            + "WHERE n.recipientId = :recipientId "
            + "ORDER BY n.createdAt DESC, n.id DESC")
    List<Notification> findRecent(@Param("recipientId") Long recipientId, Pageable pageable);

    /** 안 읽은 알림 수 */
    long countByRecipientIdAndIsReadFalse(Long recipientId);

    /**
     * 같은 알림이 이미 있는지 배치로 확인할 후보. 글 조건이 없으면 한 사람이 같은 작성자의 글에 남긴 좋아요가 모두
     * 딸려 온다. 팔로우 알림은 글이 없어 NULL도 받는다.
     */
    @Query("SELECT n FROM Notification n WHERE n.recipientId IN :recipientIds AND n.actorId IN :actorIds "
            + "AND n.type IN :types AND (n.postId IN :postIds OR n.postId IS NULL)")
    List<Notification> findCandidates(@Param("recipientIds") Collection<Long> recipientIds,
                                      @Param("actorIds") Collection<Long> actorIds,
                                      @Param("types") Collection<NotificationType> types,
                                      @Param("postIds") Collection<Long> postIds);

    @Modifying(clearAutomatically = true)
    @Query("UPDATE Notification n SET n.isRead = true "
            + "WHERE n.recipientId = :recipientId AND n.isRead = false")
    int markAllAsRead(@Param("recipientId") Long recipientId);

    /*
     * 아래는 대상이 지워졌을 때 쓴다. 배지를 갱신할 사람(안 읽은 알림이 있던 받는 사람)을 먼저 조회하고 지운다.
     * 벌크 DELETE는 영속성 컨텍스트를 거치지 않으므로, 앞서 저장한 처리 기록을 먼저 flush하고 끝나면 비운다.
     */

    /** 지워지는 회원 본인은 배지를 볼 사람이 없어 뺀다. 본인이 받는 알림은 보낸 사람이 항상 남이라 actorId 조건으로 족하다 */
    @Query("SELECT DISTINCT n.recipientId FROM Notification n WHERE n.actorId = :userId AND n.isRead = false")
    List<Long> findUnreadRecipientIdsByActorId(@Param("userId") Long userId);

    @Query("SELECT DISTINCT n.recipientId FROM Notification n WHERE n.postId = :postId AND n.isRead = false")
    List<Long> findUnreadRecipientIdsByPostId(@Param("postId") Long postId);

    @Query("SELECT DISTINCT n.recipientId FROM Notification n WHERE n.commentId = :commentId AND n.isRead = false")
    List<Long> findUnreadRecipientIdsByCommentId(@Param("commentId") Long commentId);

    boolean existsByRecipientIdAndActorIdAndCreatedAtLessThanEqualAndIsReadFalse(Long recipientId, Long actorId,
                                                                                LocalDateTime until);

    /** 차단 때 받는 사람이 그 사람에게서 until까지 받은 알림을 지운다 */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM Notification n WHERE n.recipientId = :recipientId AND n.actorId = :actorId "
            + "AND n.createdAt <= :until")
    void deleteByActorUntil(@Param("recipientId") Long recipientId, @Param("actorId") Long actorId,
                            @Param("until") LocalDateTime until);

    /** 회원이 받은 알림과 보낸 알림 */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM Notification n WHERE n.recipientId = :userId OR n.actorId = :userId")
    void deleteByUser(@Param("userId") Long userId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM Notification n WHERE n.postId = :postId")
    void deleteByPost(@Param("postId") Long postId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM Notification n WHERE n.commentId = :commentId")
    void deleteByComment(@Param("commentId") Long commentId);
}
