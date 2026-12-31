package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.messages.notification.NotificationEvent;
import com.example.sns.entity.User;
import com.example.sns.repository.FollowRepository;
import com.example.sns.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

@ExtendWith(MockitoExtension.class)
class FollowServiceTest {

    @Mock
    private FollowRepository followRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Mock
    private UserBlockService userBlockService;

    private FollowService followService;

    private User me;
    private User other;

    @BeforeEach
    void setUp() {
        followService = new FollowService(followRepository, userRepository, eventPublisher, null, userBlockService,
                new FollowRemover(followRepository, eventPublisher));
        // 잠그는 순서는 UserRepository의 default 메서드에 있어 mock이 실제 코드를 부르게 한다
        lenient().when(userRepository.lockActorAndTarget(any(), any())).thenCallRealMethod();
        lenient().doCallRealMethod().when(userRepository).lockActor(any());
        lenient().when(userRepository.findActiveById(any())).thenCallRealMethod();

        me = new User();
        me.setId(1L);
        me.setUsername("me");

        other = new User();
        other.setId(2L);
        other.setUsername("other");
    }

    @Test
    @DisplayName("새로 팔로우하면 알림 이벤트를 낸다")
    void 팔로우한다() {
        lockBoth();
        when(followRepository.insertIgnore(eq(1L), eq(2L), any())).thenReturn(1);

        followService.follow(1L, 2L);

        verify(eventPublisher).publishEvent(any(NotificationEvent.class));
    }

    @Test
    @DisplayName("이미 팔로우 중이면 알림 이벤트를 내지 않는다")
    void 이미_팔로우_중이면_이벤트가_없다() {
        lockBoth();

        followService.follow(1L, 2L);

        verify(eventPublisher, never()).publishEvent(any(NotificationEvent.class));
    }

    @Test
    @DisplayName("지운 팔로우가 있을 때만 취소 이벤트를 낸다")
    void 팔로우를_취소한다() {
        when(userRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(me));
        when(userRepository.findById(2L)).thenReturn(Optional.of(other));
        when(followRepository.deleteByFollowerIdAndFollowingId(1L, 2L)).thenReturn(1, 0);

        followService.unfollow(1L, 2L);
        followService.unfollow(1L, 2L);

        verify(eventPublisher, times(1)).publishEvent(any(NotificationEvent.class));
    }

    @Test
    @DisplayName("자기 자신은 팔로우할 수 없다")
    void 자기자신은_팔로우할_수_없다() {
        assertThatThrownBy(() -> followService.follow(1L, 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("자기 자신");

        verifyNoInteractions(followRepository);
    }

    @Test
    @DisplayName("정지된 유저는 팔로우할 수 없다")
    void 정지된_유저는_팔로우할_수_없다() {
        other.setSuspendedUntil(LocalDateTime.now().plusDays(1));
        lockBoth();

        assertThatThrownBy(() -> followService.follow(1L, 2L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("정지");

        verifyNoInteractions(followRepository);
    }

    @Test
    @DisplayName("두 회원 행은 누가 팔로우하든 id가 작은 쪽부터 잠근다")
    void id_순서로_잠근다() {
        lockBoth();
        when(userRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(other));
        when(userRepository.findByIdForShare(1L)).thenReturn(Optional.of(me));

        followService.follow(1L, 2L);
        followService.follow(2L, 1L);

        InOrder order = inOrder(userRepository);
        order.verify(userRepository).findByIdForUpdate(1L);
        order.verify(userRepository).findByIdForShare(2L);
        order.verify(userRepository).findByIdForShare(1L);
        order.verify(userRepository).findByIdForUpdate(2L);
    }

    private void lockBoth() {
        when(userRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(me));
        when(userRepository.findByIdForShare(2L)).thenReturn(Optional.of(other));
    }
}
