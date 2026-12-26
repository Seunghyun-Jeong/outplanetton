package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RecommendationMergeTest {

    @Test
    @DisplayName("두 통로에 나온 글이 한 통로에서만 1위인 글보다 앞선다")
    void 두_통로에_나온_글이_앞선다() {
        List<Long> merged = RecommendationService.merge(List.of(List.of(1L, 3L), List.of(2L, 3L)), 10);

        assertThat(merged).containsExactly(3L, 1L, 2L);
    }

    @Test
    @DisplayName("점수가 같으면 앞 통로의 글이 먼저다")
    void 동점은_통로_순서() {
        List<Long> merged = RecommendationService.merge(
                List.of(List.of(1L, 4L), List.of(2L, 5L), List.of(3L, 6L)), 10);

        assertThat(merged).containsExactly(1L, 2L, 3L, 4L, 5L, 6L);
    }

    @Test
    @DisplayName("상한까지만 남긴다")
    void 상한() {
        List<Long> merged = RecommendationService.merge(List.of(List.of(1L, 2L, 3L), List.of(4L)), 2);

        assertThat(merged).containsExactly(1L, 4L);
    }

    @Test
    @DisplayName("홈은 팔로잉 2개 뒤에 추천 1개를 섞는다")
    void 팔로잉_2개에_추천_1개() {
        List<Long> mixed = RecommendationService.mix(List.of(1L, 2L, 3L, 4L), List.of(11L, 12L), 10);

        assertThat(mixed).containsExactly(1L, 2L, 11L, 3L, 4L, 12L);
    }

    @Test
    @DisplayName("홈을 섞을 때 한쪽이 먼저 떨어지면 남은 쪽을 이어 붙인다")
    void 한쪽이_먼저_떨어지면() {
        assertThat(RecommendationService.mix(List.of(1L), List.of(11L, 12L, 13L), 10))
                .containsExactly(1L, 11L, 12L, 13L);
        assertThat(RecommendationService.mix(List.of(1L, 2L, 3L, 4L, 5L), List.of(11L), 10))
                .containsExactly(1L, 2L, 11L, 3L, 4L, 5L);
        assertThat(RecommendationService.mix(List.of(), List.of(11L), 10)).containsExactly(11L);
        assertThat(RecommendationService.mix(List.of(1L), List.of(), 10)).containsExactly(1L);
    }

    @Test
    @DisplayName("홈을 섞은 목록은 상한까지만 남긴다")
    void 섞기_상한() {
        assertThat(RecommendationService.mix(List.of(1L, 2L, 3L), List.of(11L, 12L), 4))
                .containsExactly(1L, 2L, 11L, 3L);
    }
}
