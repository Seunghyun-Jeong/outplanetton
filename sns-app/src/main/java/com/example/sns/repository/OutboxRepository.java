package com.example.sns.repository;

import com.example.sns.entity.Outbox;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxRepository extends JpaRepository<Outbox, Long> {

    @Query("SELECT o FROM Outbox o WHERE o.processedAt IS NULL AND o.failedAt IS NULL ORDER BY o.id")
    List<Outbox> findPending(Limit limit);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Outbox o SET o.processedAt = :now WHERE o.id IN :ids")
    void markProcessed(@Param("ids") List<Long> ids, @Param("now") LocalDateTime now);

    /** 실패로 확정된 행은 원인을 보려고 남기고, 처리된 행만 지운다 */
    @Query("SELECT o.id FROM Outbox o WHERE o.processedAt < :cutoff ORDER BY o.id")
    List<Long> findProcessedIdsBefore(@Param("cutoff") LocalDateTime cutoff, Limit limit);
}
