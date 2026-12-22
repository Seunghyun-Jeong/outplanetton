package com.example.notification.repository;

import com.example.notification.entity.NotificationLatestAction;
import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface NotificationLatestActionRepository extends JpaRepository<NotificationLatestAction, String> {

    @Transactional
    @Modifying
    @Query("DELETE FROM NotificationLatestAction a WHERE a.updatedAt < :cutoff")
    int deleteUpdatedBefore(@Param("cutoff") LocalDateTime cutoff);
}
