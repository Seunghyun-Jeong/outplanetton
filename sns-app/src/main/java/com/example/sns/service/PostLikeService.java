package com.example.sns.service;

import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationType;
import com.example.messages.web.NotFoundException;
import com.example.sns.repository.PostLikeRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PostLikeService {
    private final PostRepository postRepository;
    private final UserRepository userRepository;
    private final PostLikeRepository postLikeRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final UserBlockService userBlockService;

    /**
     * 트랜잭션으로 묶는 이유: 알림 이벤트는 같은 트랜잭션에서 Outbox에 적혀야 한다(OutboxEventListener).
     * 이미 좋아요한 글이면 넣은 행이 없으므로 이벤트도 없다. 같은 요청이 여러 번 와도 알림은 한 번이다.
     */
    @Transactional
    public void like(Long postId, String username) {
        User user = userRepository.lockByUsername(username);
        Post post = postRepository.require(postId);
        userBlockService.requireVisible(user.getId(), post);

        if (postLikeRepository.insertIgnore(user.getId(), post.getId(), LocalDateTime.now()) == 1) {
            // 게시글 작성자에게 알림
            eventPublisher.publishEvent(NotificationEvent.created(
                    post.getAuthor().getId(), user.getId(), NotificationType.POST_LIKE, post.getId()));
        }
    }

    @Transactional
    public void unlike(Long postId, String username) {
        User user = userRepository.lockByUsername(username);
        Post post = postRepository.require(postId);

        if (postLikeRepository.deleteByUserIdAndPostId(user.getId(), post.getId()) == 1) {
            eventPublisher.publishEvent(NotificationEvent.cancelled(
                    post.getAuthor().getId(), user.getId(), NotificationType.POST_LIKE, post.getId()));
        }
    }

    public long countLikes(Long postId) {
        return postLikeRepository.countByPost(requireActivePost(postId));
    }

    public boolean hasUserLikedPost(Long postId, String username) {
        User user = findUser(username);
        return postLikeRepository.existsByPostAndUser(requireActivePost(postId), user);
    }

    /** 탈퇴 유예 중인 사람의 글만 거른다. 좋아요 수와 여부는 차단 관계를 보지 않아 보는 사람 없이 확인한다 */
    private Post requireActivePost(Long postId) {
        Post post = postRepository.require(postId);
        userBlockService.requireVisible(null, post);
        return post;
    }

    private User findUser(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));
    }
}
