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
    /** 팔로워 / 팔로잉 목록을 한 번에 불러오는 사람 수 */
    private static final int FOLLOW_PAGE_SIZE = 20;

    private final FollowRepository followRepository;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final PhotoUrls photoUrls;

    /**
     * 트랜잭션의 첫 쿼리부터 두 회원 행을 id가 작은 쪽부터 잠근다. 내 행은 배타(같은 사람의 요청을 차례로 처리), 상대는 공유 잠금이다.
     * 상대의 공유 잠금은 INSERT의 외래 키 확인이 어차피 잡는 것을 순서에 맞춰 미리 잡는 것이다. 내 행만 잠그면 서로 동시에
     * 팔로우한 두 사람이 상대 행을 기다려 데드락이 난다. MySQL 8.4에서 SQL만으로 1회씩 잰 값은 서로 팔로우와 취소 3,000건에
     * 데드락이 내 행만 749건, 이 방식 0건이고, 16명이 한 계정을 팔로우할 때 두 행 모두 배타 550건/s, 이 방식 1,883건/s였다.
     * 감수하는 것: 유니크 인덱스에서 이웃한 회원들이 같은 계정을 취소한 직후 동시에 다시 팔로우하면 갭 잠금 때문에 드물게
     * 데드락이 난다(6,400건 중 44건, 새 팔로우만 4,800건은 0건).
     */
    @Transactional
    public void follow(Long followerId, Long targetUserId) {
        requireOther(followerId, targetUserId);
        Optional<User> found;
        if (followerId < targetUserId) {
            lockFollower(followerId);
            found = userRepository.findByIdForShare(targetUserId);
        } else {
            found = userRepository.findByIdForShare(targetUserId);
            lockFollower(followerId);
        }
        User target = requireActive(found);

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
        lockFollower(followerId);
        User target = requireActive(userRepository.findById(targetUserId));

        if (followRepository.deleteByFollowerIdAndFollowingId(followerId, target.getId()) == 1) {
            eventPublisher.publishEvent(NotificationEvent.cancelled(
                    target.getId(), followerId, NotificationType.FOLLOW, null));
        }
    }

    private void requireOther(Long followerId, Long targetUserId) {
        if (followerId.equals(targetUserId)) {
            throw new IllegalArgumentException("자기 자신은 팔로우할 수 없습니다.");
        }
    }

    private void lockFollower(Long followerId) {
        userRepository.findByIdForUpdate(followerId)
                .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));
    }

    private User requireActive(Optional<User> found) {
        User target = found.orElseThrow(() -> new NotFoundException("팔로우할 유저를 찾을 수 없습니다."));
        if (target.isSuspended()) {
            throw new IllegalArgumentException("이용이 정지된 유저입니다.");
        }
        return target;
    }

    /*
     * 수와 팔로우 여부는 사람을 엔티티로 읽지 않고 id로 바로 센다.
     * 사람이 있는지는 부르는 쪽이 이미 확인했다(프로필은 프로필 조회, 팔로우와 취소는 그 처리 안에서).
     * 따로 물어보는 API는 requireUser로 먼저 확인한다.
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
     * 나를 팔로우하는 사람 한 묶음 (최근에 팔로우한 순, 정지 유저 제외).
     * beforeAt, beforeId가 없으면 첫 묶음이고, 있으면 그 사람보다 먼저 팔로우한 사람부터 이어서 준다.
     */
    public FollowPageDto getFollowers(Long userId, LocalDateTime beforeAt, Long beforeId) {
        requireUser(userId);
        LocalDateTime now = LocalDateTime.now();
        Slice<FollowUserDto> slice = beforeAt == null
                ? followRepository.findFollowers(userId, now, followPage())
                : followRepository.findFollowersBefore(userId, now, beforeAt, beforeId, followPage());
        return toPage(slice);
    }

    /** 내가 팔로우하는 사람 한 묶음 (최근에 팔로우한 순, 정지 유저 제외) */
    public FollowPageDto getFollowingList(Long userId, LocalDateTime beforeAt, Long beforeId) {
        requireUser(userId);
        LocalDateTime now = LocalDateTime.now();
        Slice<FollowUserDto> slice = beforeAt == null
                ? followRepository.findFollowing(userId, now, followPage())
                : followRepository.findFollowingBefore(userId, now, beforeAt, beforeId, followPage());
        return toPage(slice);
    }

    private FollowPageDto toPage(Slice<FollowUserDto> slice) {
        return new FollowPageDto(slice.getContent().stream()
                .map(user -> user.withProfileImageUrl(photoUrls.of(user.getProfileImageUrl())))
                .toList(), slice.hasNext());
    }

    /** 없는 사람의 목록이나 수는 빈 값이 아니라 404로 알린다. 엔티티는 필요 없으므로 있는지만 본다 */
    public void requireUser(Long userId) {
        if (!userRepository.existsById(userId)) {
            throw new NotFoundException("유저를 찾을 수 없습니다.");
        }
    }

    private PageRequest followPage() {
        return PageRequest.of(0, FOLLOW_PAGE_SIZE);
    }

    /** currentUserId 가 targetUserId 를 팔로우 중인지 */
    public boolean isFollowing(Long currentUserId, Long targetUserId) {
        if (currentUserId == null || currentUserId.equals(targetUserId)) {
            return false;
        }
        return followRepository.existsByFollower_IdAndFollowing_Id(currentUserId, targetUserId);
    }
}
