package com.example.sns.service;

import com.example.sns.dto.FeedCursor;
import com.example.sns.repository.PostHashtagRepository;
import com.example.sns.repository.PostLikeRepository;
import com.example.sns.repository.PostRepository;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * 홈과 검색 탭의 글 id 목록을 만든다.
 *
 * 세 통로(함께 좋아요, 해시태그, 인기글)의 후보를 요청 때 계산해 순위로 합치고, 그 결과를 저장해 두고 나눠 읽는다.
 * 좋아요가 늘면 순위가 바뀌므로 페이지마다 다시 계산하면 글이 겹치거나 빠진다.
 * 로그인한 검색 탭은 추천 그대로이고, 홈은 팔로잉 글 사이에 추천 글을 섞는다. 비로그인 검색 탭은 인기글이다.
 *
 * 단계마다 상한을 두는 것은 좋아요가 많은 글과 사용자를 거치면 읽는 행이 상한 없이 늘기 때문이다.
 * MySQL 8.4(회원 3만, 글 20만, 좋아요 150만)에서 함께 좋아요는 상한 없이 66~121ms(1회씩),
 * 상한을 둔 지금 쿼리 두 개는 합쳐 평균 약 5ms(각 90회 안팎)였다.
 */
@Service
@RequiredArgsConstructor
public class RecommendationService {
    private static final int RECENT_LIKES_FOR_SIMILAR = 20;
    private static final int RECENT_LIKES_FOR_TAGS = 50;
    private static final int SIMILAR_USERS = 100;
    private static final int LIKER_CANDIDATES = 200;
    private static final int FREQUENT_TAGS = 10;
    private static final int TAG_CANDIDATES = 200;
    private static final int POPULAR_CANDIDATES = 300;
    private static final int RECENT_DAYS = 30;
    private static final int POPULAR_DAYS = 7;
    private static final int LIST_SIZE = 300;
    private static final int FOLLOWING_PER_RECOMMENDED = 2;
    /** Reciprocal Rank Fusion에서 흔히 쓰는 값. 통로의 위쪽 몇 위 사이의 점수 차이를 완만하게 한다 */
    private static final int RANK_CONSTANT = 60;

    private final PostRepository postRepository;
    private final PostLikeRepository postLikeRepository;
    private final PostHashtagRepository postHashtagRepository;
    private final RecommendedFeedStore store;

    /** next는 다음 페이지 요청에 붙일 쿼리 문자열이고, 없으면 null */
    public record Page(List<Long> postIds, String next) {}

    /** 로그인한 홈. 팔로잉 글 2개마다 추천 글 1개 */
    public Page homePage(Long userId, String listId, int position, int size) {
        return page(userId, listId, position, size, () -> {
            List<Long> recommended = recommend(userId);
            return mix(following(userId), recommended, LIST_SIZE);
        });
    }

    /** 검색 탭. userId가 null이면 비로그인이다 */
    public Page searchPage(Long userId, String listId, int position, int size) {
        return page(userId, listId, position, size,
                () -> userId == null ? popularThenLatest() : recommend(userId));
    }

    /** 저장해 둔 목록의 position부터 size개. 목록 id가 없거나 만료됐으면 새로 만들어 첫 페이지를 준다 */
    private Page page(Long userId, String listId, int position, int size, Supplier<List<Long>> create) {
        Optional<List<Long>> saved = listId == null ? Optional.empty() : store.find(userId, listId);
        if (saved.isPresent()) {
            return slice(listId, saved.get(), position, size);
        }
        List<Long> postIds = create.get();
        return slice(store.save(userId, postIds), postIds, 0, size);
    }

    private Page slice(String listId, List<Long> postIds, int position, int size) {
        int from = Math.min(position, postIds.size());
        int to = Math.min(from + size, postIds.size());
        String next = to < postIds.size() ? "list=" + listId + "&position=" + to : null;
        return new Page(postIds.subList(from, to), next);
    }

    private List<Long> recommend(Long userId) {
        LocalDateTime now = LocalDateTime.now();
        // Redis를 가장 먼저 읽는다. 멈춰 있으면 DB 계산 없이 바로 최신순 피드로 넘어간다
        List<Long> popular = popular(now);
        List<Long> recentLikes = postLikeRepository.findRecentLikedPostIds(userId,
                PageRequest.of(0, RECENT_LIKES_FOR_TAGS));

        List<Long> merged = merge(List.of(
                byLikers(userId, recentLikes, now),
                byTags(userId, recentLikes, now),
                recommendable(userId, popular, now)), LIST_SIZE);
        if (merged.size() == LIST_SIZE) {
            return merged;
        }
        // 좋아요 기록이 없거나 최근 활동이 적으면 탭이 비므로 최신 글로 뒤를 채운다
        Set<Long> filled = new LinkedHashSet<>(merged);
        List<Long> latest = postRepository.findLatestIds(PageRequest.of(0, LIST_SIZE));
        filled.addAll(recommendable(userId, latest, now));
        return filled.stream().limit(LIST_SIZE).toList();
    }

    /** 내 글과 팔로우한 사람의 글, 최신순 */
    private List<Long> following(Long userId) {
        PageRequest page = PageRequest.of(0, LIST_SIZE);
        return Stream.concat(
                        postRepository.findFollowedPosts(userId, page).stream(),
                        postRepository.findOwnPosts(userId, page).stream())
                .sorted(Comparator.comparing(FeedCursor::createdAt).thenComparing(FeedCursor::id).reversed())
                .limit(LIST_SIZE)
                .map(FeedCursor::id)
                .toList();
    }

    /** 비로그인은 사람마다 뺄 글이 없어 제외 조건 없이 그대로 쓴다 */
    private List<Long> popularThenLatest() {
        Set<Long> filled = new LinkedHashSet<>(popular(LocalDateTime.now()));
        if (filled.size() < LIST_SIZE) {
            filled.addAll(postRepository.findLatestIds(PageRequest.of(0, LIST_SIZE)));
        }
        return filled.stream().limit(LIST_SIZE).toList();
    }

    private List<Long> byLikers(Long userId, List<Long> recentLikes, LocalDateTime now) {
        if (recentLikes.isEmpty()) {
            return List.of();
        }
        List<Long> similarUsers = postLikeRepository.findSimilarUserIds(userId,
                recentLikes.subList(0, Math.min(RECENT_LIKES_FOR_SIMILAR, recentLikes.size())),
                PageRequest.of(0, SIMILAR_USERS));
        if (similarUsers.isEmpty()) {
            return List.of();
        }
        return postRepository.findRecommendedByLikers(userId, similarUsers, now.minusDays(RECENT_DAYS), now,
                PageRequest.of(0, LIKER_CANDIDATES));
    }

    private List<Long> byTags(Long userId, List<Long> recentLikes, LocalDateTime now) {
        if (recentLikes.isEmpty()) {
            return List.of();
        }
        List<Long> tags = postHashtagRepository.findFrequentTagIds(recentLikes, PageRequest.of(0, FREQUENT_TAGS));
        if (tags.isEmpty()) {
            return List.of();
        }
        return postRepository.findRecommendedByTags(userId, tags, now.minusDays(RECENT_DAYS), now,
                PageRequest.of(0, TAG_CANDIDATES));
    }

    /** 인기글은 누구에게나 같아서 캐시해 서버들이 같이 쓴다 */
    private List<Long> popular(LocalDateTime now) {
        return store.findPopular().orElseGet(() -> {
            List<Long> postIds = postLikeRepository.findPopularPostIds(now.minusDays(POPULAR_DAYS),
                    PageRequest.of(0, POPULAR_CANDIDATES));
            store.savePopular(postIds);
            return postIds;
        });
    }

    /** 누구에게나 같은 후보에 사람마다 다른 제외 조건을 적용한다. 받은 순서는 유지한다 */
    private List<Long> recommendable(Long userId, List<Long> postIds, LocalDateTime now) {
        if (postIds.isEmpty()) {
            return List.of();
        }
        Set<Long> allowed = new HashSet<>(postRepository.findRecommendableIds(userId, postIds, now));
        return postIds.stream().filter(allowed::contains).toList();
    }

    /**
     * 통로마다 점수의 단위(좋아요한 사람 수, 겹치는 태그 수)가 달라 통로 안의 순위로 합친다.
     * 점수가 같으면 앞 통로의 글이 먼저다.
     */
    static List<Long> merge(List<List<Long>> channels, int limit) {
        Map<Long, Double> scores = new LinkedHashMap<>();
        for (List<Long> channel : channels) {
            for (int i = 0; i < channel.size(); i++) {
                scores.merge(channel.get(i), 1.0 / (RANK_CONSTANT + i + 1), Double::sum);
            }
        }
        return scores.entrySet().stream()
                .sorted(Map.Entry.comparingByValue(Comparator.reverseOrder()))
                .limit(limit)
                .map(Map.Entry::getKey)
                .toList();
    }

    /** 팔로잉 2개, 추천 1개 순서로 섞는다. 한쪽이 떨어지면 남은 쪽을 이어 붙인다 */
    static List<Long> mix(List<Long> following, List<Long> recommended, int limit) {
        List<Long> mixed = new ArrayList<>();
        int f = 0;
        int r = 0;
        while (mixed.size() < limit && (f < following.size() || r < recommended.size())) {
            boolean recommendedTurn = mixed.size() % (FOLLOWING_PER_RECOMMENDED + 1) == FOLLOWING_PER_RECOMMENDED;
            if (r < recommended.size() && (recommendedTurn || f >= following.size())) {
                mixed.add(recommended.get(r++));
            } else {
                mixed.add(following.get(f++));
            }
        }
        return mixed;
    }
}
