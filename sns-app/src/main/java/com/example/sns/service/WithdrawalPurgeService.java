package com.example.sns.service;

import com.example.messages.member.MemberEvent;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.DeletedTarget;
import com.example.sns.entity.User;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 유예 기간이 지난 탈퇴 회원을 완전히 지운다.
 *
 * 탈퇴 요청에서 바로 지우지 않고 여기서 한 명씩 지우는 이유: 회원 삭제는 그 사람이 누른 좋아요와 그 사람의 글에 달린
 * 좋아요를 함께 지워, 서로 얽힌 두 명을 동시에 지우면 같은 행을 반대 순서로 잠가 데드락이 난다.
 * ShedLock으로 한 서버만 돌고 차례로 지우므로 삭제끼리는 겹치지 않는다. 다른 요청과의 데드락은 남아 있어,
 * 실패한 사람은 건너뛰고 다음 실행에서 다시 지운다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WithdrawalPurgeService {

    private static final int BATCH_SIZE = 100;

    /**
     * 이 시간이 지나면 새 회원을 시작하지 않고 남은 사람은 다음 실행에서 지운다. 좋아요 5,000개를 누른 회원 삭제가
     * 약 1초(MySQL 8.4 컨테이너 측정)라 그런 회원만 있어도 수백 명을 지우고, ShedLock 잠금 15분 안에 끝난다.
     */
    private static final Duration TIME_LIMIT = Duration.ofMinutes(10);

    private final UserRepository userRepository;
    private final PostRepository postRepository;
    private final CommentRepository commentRepository;
    private final UserBlockService userBlockService;
    private final PhotoDeletionService photoDeletionService;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;

    public void purgeExpired() {
        LocalDateTime cutoff = LocalDateTime.now().minus(User.WITHDRAWAL_GRACE_PERIOD);
        long startedAt = System.nanoTime();
        long lastId = 0;
        List<Long> batch;
        do {
            batch = userRepository.findWithdrawalExpiredIds(cutoff, lastId, Limit.of(BATCH_SIZE));
            for (Long userId : batch) {
                if (System.nanoTime() - startedAt >= TIME_LIMIT.toNanos()) {
                    break;
                }
                lastId = userId;
                try {
                    transactionTemplate.executeWithoutResult(status -> purge(userId, cutoff));
                } catch (RuntimeException e) {
                    // 예외 메시지에는 SQL의 값이 들어갈 수 있어 종류만 남긴다
                    log.warn("탈퇴 회원 삭제 실패, 다음 실행에서 다시 시도한다: userId={}, {}",
                            userId, NestedExceptionUtils.getMostSpecificCause(e).getClass().getSimpleName());
                }
            }
        } while (batch.size() == BATCH_SIZE && System.nanoTime() - startedAt < TIME_LIMIT.toNanos());
    }

    private void purge(Long userId, LocalDateTime cutoff) {
        // 잠근 뒤 다시 확인한다. 목록을 읽은 뒤에 로그인해 취소했을 수 있다
        User user = userRepository.findByIdForUpdate(userId)
                .filter(found -> found.isWithdrawalPending() && !found.getWithdrawalRequestedAt().isAfter(cutoff))
                .orElse(null);
        if (user == null) {
            return;
        }

        // 함께 지워지는 것 중 알림이 가리킬 수 있는 대상은 지우기 전에 조회해 둔다.
        // 내 댓글에 달린 남의 답글은 cascade로 지워지는데, 그 답글의 알림은 보낸 사람과 받는 사람이 모두 남일 수 있다
        List<Long> postIds = postRepository.findIdsByAuthorId(userId);
        List<Long> replyIds = commentRepository.findOthersReplyIdsByParentAuthorId(userId);

        postRepository.findImageUrlsByAuthorId(userId).forEach(photoDeletionService::schedule);
        photoDeletionService.schedule(user.getProfileImageUrl());

        userBlockService.deleteAllOf(userId);
        // 남은 리프레시 토큰까지 User의 cascade로 함께 지워진다
        userRepository.delete(user);

        eventPublisher.publishEvent(MemberEvent.withdrawn(userId, user.getVersion()));
        publishDeleted(DeletedTarget.Kind.USER, userId);
        postIds.forEach(postId -> publishDeleted(DeletedTarget.Kind.POST, postId));
        replyIds.forEach(replyId -> publishDeleted(DeletedTarget.Kind.COMMENT, replyId));
    }

    private void publishDeleted(DeletedTarget.Kind kind, Long id) {
        eventPublisher.publishEvent(NotificationEvent.targetDeleted(kind, id));
    }
}
