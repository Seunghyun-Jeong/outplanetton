package com.example.sns.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 저장소에서 지울 사진. 글이나 프로필 사진 하나가 한 행이고, 크기별 파일은 지울 때 계산한다(PhotoUrls.files) */
@Entity
@Getter
@NoArgsConstructor
public class PhotoDeletion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** DB에 있던 주소(/uploads/파일명) */
    @Column(nullable = false)
    private String imageUrl;

    /** 삭제가 밀렸을 때 얼마나 됐는지 보려고 남긴다 */
    @Column(nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    public PhotoDeletion(String imageUrl) {
        this.imageUrl = imageUrl;
    }
}
