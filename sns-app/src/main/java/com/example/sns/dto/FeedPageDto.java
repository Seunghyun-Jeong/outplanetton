package com.example.sns.dto;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 피드 한 페이지.
 * next는 다음 페이지 요청에 그대로 붙이는 쿼리 문자열이고, 다음이 없으면 null이다.
 * 커서의 모양이 피드마다 달라(키셋, 추천 목록의 위치) 화면이 카드에서 만들지 않고 서버가 정한다.
 */
@Getter
@AllArgsConstructor
public class FeedPageDto {
    private List<PostSummaryDto> posts;
    private String next;
}
