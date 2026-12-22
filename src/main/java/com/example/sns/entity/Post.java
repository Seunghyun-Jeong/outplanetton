package com.example.sns.entity;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/*
 * 피드는 최신순으로 (작성 시각, id)를 기준 삼아 "이 다음부터" 끊어 읽는다.
 * 전체 피드는 작성 시각 순서로, 팔로잉 피드는 작성자 안에서 작성 시각 순서로 읽으므로 둘 다 둔다.
 */
@Entity
@Table(indexes = {
        @Index(name = "idx_post_created", columnList = "createdAt, id"),
        @Index(name = "idx_post_user_created", columnList = "user_id, createdAt, id")
})
@Getter
@Setter
@NoArgsConstructor
public class Post {
    /** 인스타그램 캡션 한도와 같다. TEXT 칸(65,535바이트)에 한글로 채워도 한참 남는다 */
    public static final int MAX_CONTENT_LENGTH = 2200;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(columnDefinition = "TEXT")
    private String content;

    @Column(name = "thumbnail_url")
    private String imageUrl;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private User author;

    private LocalDateTime createdAt = LocalDateTime.now();
    private LocalDateTime updatedAt;

    @OneToMany(mappedBy = "post", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<Comment> comments = new ArrayList<>();

    @OneToMany(mappedBy = "post", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<PostLike> likes = new ArrayList<>();

    /** 이 게시글에 달린 해시태그 연결 */
    @OneToMany(mappedBy = "post", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<PostHashtag> hashtags = new ArrayList<>();
}
