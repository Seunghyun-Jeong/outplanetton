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
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/**
 * 저장(북마크)한 글. 글 삭제와 탈퇴 때는 DB가 지운다(on delete cascade).
 * User와 Post에 JPA cascade를 두면 한 행씩 DELETE되므로 두지 않는다.
 */
@Entity
@Table(
        uniqueConstraints = @UniqueConstraint(name = "uk_post_bookmark_user_post", columnNames = {"user_id", "post_id"}),
        indexes = @Index(name = "idx_post_bookmark_user_saved", columnList = "user_id, savedAt, id")
)
@Getter
@NoArgsConstructor
public class PostBookmark {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Post post;

    private LocalDateTime savedAt;
}
