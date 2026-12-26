package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.sns.dto.FeedPageDto;
import com.example.sns.dto.FeedQuery;
import com.example.sns.dto.PostSummaryDto;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.Transactional;

/** 검색 탭의 글. 검색어가 없으면 추천, 있으면 맞는 해시태그의 글 */
@SpringBootTest
@Transactional
class SearchFeedTest {

    @Autowired
    private PostService postService;

    @Autowired
    private HashtagService hashtagService;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    private final LocalDateTime now = LocalDateTime.now();

    private User writer;

    @BeforeEach
    void setUp() {
        redis.delete("recommend:popular");
        writer = testUsers.create("writer");
    }

    @Test
    @DisplayName("비로그인은 인기글이 최신 글보다 먼저이고, 내용이 같으면 목록 id가 같다")
    void 비로그인_추천() {
        Post popular = testPosts.create(writer, "popular", now.minusDays(1));
        testPosts.like(testUsers.create("fan"), popular, now);
        for (int i = 0; i < 14; i++) {
            testPosts.create(writer, "post " + i, now.minusMinutes(i));
        }

        FeedPageDto first = search(null);
        FeedPageDto again = search(null);
        String[] cursor = first.getNext().split("[=&]");
        FeedPageDto second = postService.getFeed(queryOf(null), null, null, cursor[1], Integer.parseInt(cursor[3]));

        assertThat(first.getPosts()).extracting(PostSummaryDto::getContent).startsWith("popular", "post 0");
        assertThat(first.getPosts()).hasSize(12);
        assertThat(again.getNext()).isEqualTo(first.getNext());
        assertThat(second.getPosts()).extracting(PostSummaryDto::getContent).containsExactly("post 11", "post 12", "post 13");
        assertThat(second.getNext()).isNull();
    }

    @Test
    @DisplayName("검색어가 있으면 맞는 태그의 글만 최신순이고 다음 페이지에 중복이 없다")
    void 검색어_최신순() {
        List<Long> matching = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            matching.add(0, tagged("#Spring " + i, now.minusMinutes(20 - i)).getId());
        }
        tagged("#summer", now);
        testPosts.create(writer, "spring 태그 없음", now);

        FeedPageDto first = search("spri");
        PostSummaryDto last = first.getPosts().get(first.getPosts().size() - 1);
        FeedPageDto second = postService.getFeed(queryOf("spri"),
                LocalDateTime.parse(last.getCreatedAt()), last.getId());

        assertThat(first.getPosts()).hasSize(12);
        assertThat(first.getNext()).startsWith("beforeAt=");
        List<Long> received = new ArrayList<>(ids(first));
        received.addAll(ids(second));
        assertThat(received).containsExactlyElementsOf(matching);
        assertThat(second.getNext()).isNull();
    }

    @Test
    @DisplayName("맞는 태그가 둘 달린 글도 한 번만 나오고, #을 붙여도 결과가 같다")
    void 태그_여럿과_해시() {
        Post both = tagged("#cat #catdog", now);

        assertThat(ids(search("cat"))).containsExactly(both.getId());
        assertThat(ids(search(" #cat "))).containsExactly(both.getId());
    }

    @Test
    @DisplayName("맞는 태그가 없으면 빈 페이지다")
    void 맞는_태그_없음() {
        tagged("#cat", now);

        for (String keyword : List.of("dog", "#")) {
            FeedPageDto page = search(keyword);
            assertThat(page.getPosts()).isEmpty();
            assertThat(page.getNext()).isNull();
        }
    }

    @Test
    @DisplayName("공백뿐인 검색어는 추천이다")
    void 공백_검색어() {
        Post post = testPosts.create(writer, "태그 없음", now);

        assertThat(ids(search("   "))).containsExactly(post.getId());
    }

    @Test
    @DisplayName("검색 탭의 카드는 작은 썸네일이다")
    void 썸네일() {
        Post post = tagged("#cat", now);
        post.setImageUrl("/uploads/post_1_a_1600");

        for (String keyword : new String[] {null, "cat"}) {
            assertThat(search(keyword).getPosts()).extracting(PostSummaryDto::getImageUrl)
                    .allMatch(url -> url.contains("_640"));
        }
    }

    private Post tagged(String content, LocalDateTime createdAt) {
        Post post = testPosts.create(writer, content, createdAt);
        hashtagService.syncTags(post);
        return post;
    }

    private FeedQuery queryOf(String keyword) {
        return FeedQuery.of("search", null, keyword, null, null);
    }

    private FeedPageDto search(String keyword) {
        return postService.getFeed(queryOf(keyword), null, null);
    }

    private List<Long> ids(FeedPageDto page) {
        return page.getPosts().stream().map(PostSummaryDto::getId).toList();
    }
}
