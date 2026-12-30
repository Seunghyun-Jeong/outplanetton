package com.example.sns.service;

import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationType;
import com.example.sns.repository.FollowRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 팔로우 행 삭제와 알림 취소. 팔로우 취소(FollowService)와 차단(UserBlockService)이 같이 쓴다.
 * FollowService에 두면 FollowService와 UserBlockService가 서로를 주입받게 된다.
 */
@Component
@RequiredArgsConstructor
class FollowRemover {
    private final FollowRepository followRepository;
    private final ApplicationEventPublisher eventPublisher;

    /** 부르는 쪽의 트랜잭션 안에서 부른다. 실제로 지운 경우에만 취소 이벤트를 낸다 */
    void remove(Long followerId, Long followingId) {
        if (followRepository.deleteByFollowerIdAndFollowingId(followerId, followingId) == 1) {
            eventPublisher.publishEvent(NotificationEvent.cancelled(
                    followingId, followerId, NotificationType.FOLLOW, null));
        }
    }
}
