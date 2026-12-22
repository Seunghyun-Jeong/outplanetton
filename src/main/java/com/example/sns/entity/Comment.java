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
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/*
 * 댓글은 게시글 상세에서 묶음 단위로 끊어 읽는다. 원 댓글은 게시글 안에서 최신순으로,
 * 답글은 원 댓글 안에서 오래된 순으로 (작성 시각, id)를 기준 삼아 "이 다음부터" 읽으므로
 * 그 순서 그대로 인덱스를 둔다.
 */
@Entity
@Table(indexes = {
        @Index(name = "idx_comment_post_parent_created", columnList = "post_id, parent_id, createdAt, id"),
        @Index(name = "idx_comment_parent_created", columnList = "parent_id, createdAt, id")
})
@Getter
@Setter
@NoArgsConstructor
public class Comment {
    /** 칸 크기(VARCHAR 255) 그대로. 늘리려면 운영 DB에 ALTER TABLE이 따로 필요하다 */
    public static final int MAX_CONTENT_LENGTH = 255;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = MAX_CONTENT_LENGTH)
    private String content;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private User author;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "post_id")
    private Post post;

    /**
     * 답글이면 원 댓글, 아니면 null.
     *
     * 답글의 답글은 새로 파지 않고 같은 부모에 붙인다. 누구에게 답한 것인지는
     * 본문의 멘션이 알려주기 때문에 깊이를 늘릴 이유가 없다.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "parent_id")
    private Comment parent;

    /**
     * 이 댓글에 달린 답글.
     *
     * orphanRemoval을 걸지 않는다. 답글은 별개의 요청으로 저장되기 때문에 이 목록이
     * 비어 있는 채로 남아 있을 수 있는데, 그 상태에서 삭제를 컬렉션에 맡기면
     * 자바가 아는 것과 DB에 있는 것이 어긋난다. 지우는 것은 서비스에서 직접 한다.
     */
    @OneToMany(mappedBy = "parent", cascade = CascadeType.REMOVE)
    private List<Comment> replies = new ArrayList<>();

    public boolean isReply() {
        return parent != null;
    }

    @OneToMany(mappedBy = "comment", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<CommentLike> likes = new ArrayList<>();

    private LocalDateTime createdAt = LocalDateTime.now();
    private LocalDateTime updatedAt;
}
