package com.example.notification.repository;

import com.example.notification.entity.ProcessedNotificationEvent;
import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface ProcessedNotificationEventRepository extends JpaRepository<ProcessedNotificationEvent, String> {

    @Transactional
    @Modifying
    @Query("DELETE FROM ProcessedNotificationEvent p WHERE p.processedAt < :cutoff")
    int deleteProcessedBefore(@Param("cutoff") LocalDateTime cutoff);
}
