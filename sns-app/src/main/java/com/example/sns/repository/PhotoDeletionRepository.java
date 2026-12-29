package com.example.sns.repository;

import com.example.sns.entity.PhotoDeletion;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PhotoDeletionRepository extends JpaRepository<PhotoDeletion, Long> {

    List<PhotoDeletion> findByIdGreaterThanOrderById(Long id, Limit limit);
}
