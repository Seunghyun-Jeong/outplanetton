package com.example.sns.service;

import com.example.sns.dto.FollowPageDto;
import com.example.sns.dto.FollowUserDto;
import com.example.sns.entity.User;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationType;
import com.example.messages.web.NotFoundException;
import com.example.messages.web.PhotoUrls;
import com.example.sns.repository.FollowRepository;
import com.example.sns.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class FollowService {
    private final FollowRepository followRepository;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final PhotoUrls photoUrls;
    private final UserBlockService userBlockService;
    private final FollowRemover followRemover;

    /** 두 회원 행을 잠그는 순서와 이유는 UserRepository.lockActorAndTarget */
    @Transactional
    public void follow(Long followerId, Long targetUserId) {
        requireOther(followerId, targetUserId);
        // 차단 관계면 차단 사실이 드러나지 않게 없는 회원과 같이 답한다
        User target = requireActive(userRepository.lockActorAndTarget(followerId, targetUserId)
                .filter(found -> !userBlockService.isBlockedBetween(followerId, found.getId())));

        if (followRepository.insertIgnore(followerId, target.getId(), LocalDateTime.now()) == 1) {
            // 팔로우 당한 사람에게 알림
            eventPublisher.publishEvent(NotificationEvent.created(
                    target.getId(), followerId, NotificationType.FOLLOW, null));
        }
    }

    /** 취소는 follow 행만 지워 상대 회원 행의 잠금이 필요 없으므로, 내 행만 잠가 같은 사람의 요청을 차례로 처리한다 */
    @Transactional
    public void unfollow(Long followerId, Long targetUserId) {
        requireOther(followerId, targetUserId);
        userRepository.lockActor(followerId);
        User target = requireActive(userRepository.findActiveById(targetUserId)
                .filter(found -> !userBlockService.isBlocking(found.getId(), followerId)));

        followRemover.remove(followerId, target.getId());
    }

    private void requireOther(Long followerId, Long targetUserId) {
        if (followerId.equals(targetUserId)) {
            throw new IllegalArgumentException("자기 자신은 팔로우할 수 없습니다.");
        }
    }

    private User requireActive(Optional<User> found) {
        // 탈퇴 유예 중인 사람은 정지 안내 없이 없는 회원과 같이 답해야 해서 먼저 거른다
        User target = found.filter(user -> !user.isWithdrawalPending())
                .orElseThrow(() -> new NotFoundException("팔로우할 유저를 찾을 수 없습니다."));
        if (target.isSuspended()) {
            throw new IllegalArgumentException("이용이 정지된 유저입니다.");
        }
        return target;
    }

    /*
     * 수와 팔로우 여부는 사람을 엔티티로 읽지 않고 id로 바로 센다.
     * 사람이 있는지는 부르는 쪽이 이미 확인했다(프로필은 프로필 조회, 팔로우와 취소는 그 처리 안에서).
     * 따로 물어보는 API는 hidesFollows로 먼저 확인한다.
     */

    /** 나를 팔로우하는 사람 수 */
    public long countFollowers(Long userId) {
        return followRepository.countByFollowing_Id(userId);
    }

    /** 내가 팔로우하는 사람 수 */
    public long countFollowing(Long userId) {
        return followRepository.countByFollower_Id(userId);
    }

    /**
     * 나를 팔로우하는 사람 한 묶음 (최근에 팔로우한 순, 정지, 탈퇴 유예 중인 유저와 보는 사람의 차단 관계 제외).
     * beforeAt, beforeId가 없으면 첫 묶음이고, 있으면 그 사람보다 먼저 팔로우한 사람부터 이어서 준다.
     */
    public FollowPageDto getFollowers(Long userId, Long viewerId, LocalDateTime beforeAt, Long beforeId) {
        if (hidesFollows(userId, viewerId)) {
            return emptyPage();
        }
        LocalDateTime now = LocalDateTime.now();
        Slice<FollowUserDto> slice = beforeAt == null
                ? followRepository.findFollowers(userId, viewerId, now, followPage())
                : followRepository.findFollowersBefore(userId, viewerId, now, beforeAt, beforeId, followPage());
        return FollowPageDto.of(slice, photoUrls);
    }

    /** 내가 팔로우하는 사람 한 묶음 (최근에 팔로우한 순, 거르는 대상은 getFollowers와 같다) */
    public FollowPageDto getFollowingList(Long userId, Long viewerId, LocalDateTime beforeAt, Long beforeId) {
        if (hidesFollows(userId, viewerId)) {
            return emptyPage();
        }
        LocalDateTime now = LocalDateTime.now();
        Slice<FollowUserDto> slice = beforeAt == null
                ? followRepository.findFollowing(userId, viewerId, now, followPage())
                : followRepository.findFollowingBefore(userId, viewerId, now, beforeAt, beforeId, followPage());
        return FollowPageDto.of(slice, photoUrls);
    }

    /**
     * 보는 사람을 차단한 사람의 수와 목록은 차단이 드러나지 않게 0과 빈 목록으로 준다.
     * 없는 사람과 탈퇴 유예 중인 사람은 빈 값이 아니라 404로 알린다.
     */
    public boolean hidesFollows(Long userId, Long viewerId) {
        if (userRepository.findActiveById(userId).isEmpty()) {
            throw new NotFoundException("유저를 찾을 수 없습니다.");
        }
        return userBlockService.isBlocking(userId, viewerId);
    }

    private FollowPageDto emptyPage() {
        return new FollowPageDto(List.of(), false);
    }

    private PageRequest followPage() {
        return PageRequest.of(0, FollowPageDto.PAGE_SIZE);
    }

    /** currentUserId 가 targetUserId 를 팔로우 중인지 */
    public boolean isFollowing(Long currentUserId, Long targetUserId) {
        if (currentUserId == null || currentUserId.equals(targetUserId)) {
            return false;
        }
        return followRepository.existsByFollower_IdAndFollowing_Id(currentUserId, targetUserId);
    }
}
