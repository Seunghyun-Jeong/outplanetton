package com.example.sns.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/*
 * 추천 후보를 고르는 쿼리용 인덱스. user_id 쪽은 내 최근 좋아요와 비슷한 사람의 최근 좋아요를,
 * likedAt 쪽은 인기글을 찾는다. MySQL 8.4에 좋아요 150만 건(글 20만)으로 잰 인기글 쿼리는
 * idx_post_like_liked로 평균 26ms(8회), 인덱스 없이는 약 16.5초였다.
 * user_id까지 넣은 것은 사람 수를 인덱스만 읽고 세기 위해서다.
 * 유니크 제약(user_id, post_id)은 idx_post_like_user_liked를 대신하지 못한다. 그쪽은 한 사람의 좋아요를 최근 순으로 읽는다.
 */
@Entity
@Table(
        uniqueConstraints = @UniqueConstraint(name = "uk_post_like_user_post", columnNames = {"user_id", "post_id"}),
        indexes = {
                @Index(name = "idx_post_like_user_liked", columnList = "user_id, likedAt, post_id"),
                @Index(name = "idx_post_like_liked", columnList = "likedAt, post_id, user_id")
        }
)
@Getter
@Setter
@NoArgsConstructor
public class PostLike {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * 누른 사람은 필요할 때만 읽는다. 바로 읽게(EAGER) 두면 좋아요 여러 개를 한 번에 읽을 때
     * 누른 사람마다 조회가 하나씩 더 나간다(좋아요 10개면 11번).
     */
    @ManyToOne(fetch = FetchType.LAZY)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    private Post post;

    private LocalDateTime likedAt = LocalDateTime.now();
}