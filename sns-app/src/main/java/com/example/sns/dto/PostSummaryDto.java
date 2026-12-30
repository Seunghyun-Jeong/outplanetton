package com.example.sns.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class PostSummaryDto {
    private Long id;
    private String author;
    private Long authorId;
    private String createdAt;
    private String updatedAt;
    private String content;
    private String imageUrl;
    /** 움직이는 GIF 글. 카드에는 정지 사진과 GIF 배지만 보여 준다 */
    private boolean gif;
    private long likeCount;
    private int commentCount;
    private boolean likedByCurrentUser;
    private boolean bookmarkedByCurrentUser;
    private boolean suspended;
}
