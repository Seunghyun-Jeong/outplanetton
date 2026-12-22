package com.example.notification.repository;

import com.example.notification.entity.DeletedNotificationTarget;
import java.time.LocalDateTime;
import java.util.Collection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface DeletedNotificationTargetRepository extends JpaRepository<DeletedNotificationTarget, String> {

    /** 이 중 하나라도 지워진 대상인지 */
    boolean existsByIdIn(Collection<String> ids);

    @Transactional
    @Modifying
    @Query("DELETE FROM DeletedNotificationTarget t WHERE t.deletedAt < :cutoff")
    int deleteDeletedBefore(@Param("cutoff") LocalDateTime cutoff);
}
