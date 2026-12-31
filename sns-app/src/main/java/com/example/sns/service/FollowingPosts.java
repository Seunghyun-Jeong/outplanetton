package com.example.sns.service;

import com.example.sns.dto.FeedCursor;
import com.example.sns.repository.PostRepository;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

/** 내 글과 팔로우한 사람의 글. 홈, 팔로잉 피드, 새 글 확인이 같이 쓴다 */
@Component
@RequiredArgsConstructor
public class FollowingPosts {
    private final PostRepository postRepository;

    /** 최신순 limit개 */
    public List<FeedCursor> latest(Long userId, LocalDateTime now, int limit) {
        PageRequest page = PageRequest.of(0, limit);
        return merge(postRepository.findFollowedPosts(userId, now, page),
                postRepository.findOwnPosts(userId, now, page), limit);
    }

    /** (beforeAt, beforeId)의 글보다 먼저 쓴 글부터 최신순 limit개 */
    public List<FeedCursor> before(Long userId, LocalDateTime now, LocalDateTime beforeAt, Long beforeId, int limit) {
        PageRequest page = PageRequest.of(0, limit);
        return merge(postRepository.findFollowedPostsBefore(userId, now, beforeAt, beforeId, page),
                postRepository.findOwnPostsBefore(userId, now, beforeAt, beforeId, page), limit);
    }

    /** (afterAt, afterId)의 글보다 나중에 쓴 글이 있는지. afterAt이 없으면 글이 하나라도 있는지 */
    public boolean hasNewer(Long userId, LocalDateTime now, LocalDateTime afterAt, Long afterId) {
        PageRequest one = PageRequest.of(0, 1);
        if (afterAt == null) {
            return !postRepository.findFollowedPosts(userId, now, one).isEmpty()
                    || !postRepository.findOwnPosts(userId, now, one).isEmpty();
        }
        return !postRepository.findFollowedPostsAfter(userId, now, afterAt, afterId, one).isEmpty()
                || !postRepository.findOwnPostsAfter(userId, now, afterAt, afterId, one).isEmpty();
    }

    /** 각각 최신순 limit개씩 읽었으므로 합쳐서 자르면 전체의 최신순 limit개다 */
    private List<FeedCursor> merge(List<FeedCursor> followed, List<FeedCursor> own, int limit) {
        return Stream.concat(followed.stream(), own.stream())
                .sorted(Comparator.comparing(FeedCursor::createdAt).thenComparing(FeedCursor::id).reversed())
                .limit(limit)
                .toList();
    }
}
