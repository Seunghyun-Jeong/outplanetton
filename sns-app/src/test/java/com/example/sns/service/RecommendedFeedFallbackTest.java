package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.sns.dto.FeedPageDto;
import com.example.sns.dto.FeedQuery;
import com.example.sns.dto.PostSummaryDto;
import com.example.sns.entity.User;
import com.example.sns.repository.PostLikeRepository;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;

/** 홈과 검색 탭의 글 id 목록을 두는 Redis나 DB가 실패할 때 */
@SpringBootTest
@Transactional
class RecommendedFeedFallbackTest {

    @Autowired
    private PostService postService;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    @MockitoBean
    private StringRedisTemplate redis;

    @MockitoSpyBean
    private PostLikeRepository postLikeRepository;

    @ParameterizedTest(name = "{0} 탭")
    @CsvSource({"all, 10", "search, 12"})
    @DisplayName("Redis가 멈추면 첫 페이지도 이어 읽기도 최신순 피드이고 다음 커서는 키셋이다")
    void Redis_장애(String tab, int pageSize) {
        when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("down"));
        User me = testUsers.create("me");
        User writer = testUsers.create("writer");
        LocalDateTime base = LocalDateTime.now().plusHours(1);
        for (int i = 0; i < 25; i++) {
            testPosts.create(writer, "post " + i, base.plusSeconds(i));
        }
        FeedQuery query = FeedQuery.of(tab, null, null, null, me.getId());

        FeedPageDto first = postService.getFeed(query, null, null);
        FeedPageDto continued = postService.getFeed(query, null, null, "list", 10);
        PostSummaryDto last = first.getPosts().get(first.getPosts().size() - 1);
        FeedPageDto second = postService.getFeed(query, LocalDateTime.parse(last.getCreatedAt()), last.getId());

        assertThat(first.getPosts()).hasSize(pageSize);
        assertThat(first.getPosts()).extracting(PostSummaryDto::getContent).startsWith("post 24");
        assertThat(first.getNext()).isEqualTo("beforeAt=" + last.getCreatedAt() + "&beforeId=" + last.getId());
        assertThat(continued.getPosts()).extracting(PostSummaryDto::getContent).startsWith("post 24");
        assertThat(continued.getNext()).startsWith("beforeAt=");
        assertThat(second.getPosts()).extracting(PostSummaryDto::getContent).startsWith("post " + (24 - pageSize));
    }

    @Test
    @DisplayName("DB 오류는 최신순 피드로 덮지 않고 그대로 드러난다")
    void DB_오류는_삼키지_않는다() {
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        doThrow(new DataAccessResourceFailureException("db down"))
                .when(postLikeRepository).findRecentLikedPostIds(any(), any());
        User me = testUsers.create("me");

        assertThatThrownBy(() -> postService.getFeed(FeedQuery.of("search", null, null, null, me.getId()), null, null))
                .isInstanceOf(DataAccessResourceFailureException.class);
    }
}
