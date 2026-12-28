package com.example.sns.repository;

import com.example.sns.entity.LoginHistory;
import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface LoginHistoryRepository extends JpaRepository<LoginHistory, Long> {

    @Transactional
    @Modifying
    @Query("delete from LoginHistory h where h.createdAt < :cutoff")
    void deleteCreatedBefore(@Param("cutoff") LocalDateTime cutoff);
}
