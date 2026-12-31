package com.example.sns.service;

import com.example.messages.block.BlockEvent;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.web.NotFoundException;
import com.example.messages.web.PhotoUrls;
import com.example.sns.dto.FollowPageDto;
import com.example.sns.entity.Comment;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserBlockRepository;
import com.example.sns.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 차단과 해제, 차단 관계 판정. 목록 쿼리에서 거르는 조건은 PostRepository.NOT_BLOCKED이고,
 * 한 건을 확인하거나 이미 읽은 사람들을 거를 때는 여기의 판정을 쓴다.
 */
@Service
@RequiredArgsConstructor
public class UserBlockService {
    private final UserBlockRepository userBlockRepository;
    private final UserRepository userRepository;
    private final FollowRemover followRemover;
    private final PhotoUrls photoUrls;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * 팔로우와 같은 순서로 두 회원 행을 잠가, 동시에 온 팔로우와 차례로 처리되게 한다.
     * 그러지 않으면 팔로우가 차단 여부를 확인한 뒤 저장해 차단 뒤에도 팔로우가 남는다.
     */
    @Transactional
    public void block(Long blockerId, Long targetId) {
        requireOther(blockerId, targetId);
        User target = userRepository.lockActorAndTarget(blockerId, targetId)
                .filter(found -> !found.isWithdrawalPending())
                .orElseThrow(this::userNotFound);
        // 관리자를 차단할 수 있으면 신고된 글을 관리자가 못 보게 만들 수 있다
        if (target.getRole() == User.Role.ADMIN) {
            throw new IllegalArgumentException("관리자는 차단할 수 없습니다.");
        }

        boolean added = userBlockRepository.insertIgnore(blockerId, targetId, LocalDateTime.now()) == 1;
        followRemover.remove(blockerId, targetId);
        followRemover.remove(targetId, blockerId);
        if (added) {
            eventPublisher.publishEvent(BlockEvent.block(blockerId, targetId, nextVersion(blockerId)));
            // 둘 사이의 지난 알림은 알림 앱이 지운다
            eventPublisher.publishEvent(NotificationEvent.actorBlocked(blockerId, targetId));
            eventPublisher.publishEvent(NotificationEvent.actorBlocked(targetId, blockerId));
        }
    }

    @Transactional
    public void unblock(Long blockerId, Long targetId) {
        requireOther(blockerId, targetId);
        userRepository.lockActor(blockerId);
        if (userRepository.findActiveById(targetId).isEmpty()) {
            throw userNotFound();
        }
        if (userBlockRepository.deleteByBlockerIdAndBlockedId(blockerId, targetId) == 1) {
            eventPublisher.publishEvent(BlockEvent.unblock(blockerId, targetId, nextVersion(blockerId)));
        }
    }

    /** blockerId가 blockedId를 차단했는지 (한 방향). 둘 중 하나가 null(비로그인)이면 false */
    public boolean isBlocking(Long blockerId, Long blockedId) {
        if (blockerId == null || blockedId == null) {
            return false;
        }
        return userBlockRepository.existsByBlocker_IdAndBlocked_Id(blockerId, blockedId);
    }

    /** otherIds 중 userId와 차단 관계(양방향)인 사람. 비로그인(null)이면 비어 있다 */
    public Set<Long> blockedAmong(Long userId, Collection<Long> otherIds) {
        if (userId == null || otherIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(userBlockRepository.findBlockedAmong(userId, otherIds));
    }

    public boolean isBlockedBetween(Long userId, Long otherId) {
        return !blockedAmong(userId, List.of(otherId)).isEmpty();
    }

    /** 차단 관계인 사람과 탈퇴 유예 중인 사람의 글은 없는 글과 같이 답한다 */
    public void requireVisible(Long viewerId, Post post) {
        if (post.getAuthor().isWithdrawalPending() || isBlockedBetween(viewerId, post.getAuthor().getId())) {
            throw PostRepository.notFound();
        }
    }

    /**
     * 댓글이 안 보이는지. 글 작성자, 댓글 작성자, 답글이면 원 댓글 작성자 중 하나라도 탈퇴 유예 중이면 누구에게나 안 보이고,
     * 차단 관계면 그 사람에게 안 보인다
     */
    public boolean hidesComment(Long userId, Comment comment) {
        if (hiddenByWithdrawal(comment)) {
            return true;
        }
        return userId != null && !blockedAmong(userId, ids(visibilityAuthors(comment))).isEmpty();
    }

    /** 작성자 중 탈퇴 유예 중인 사람이 있어 누구에게나 안 보이는지 */
    public boolean hiddenByWithdrawal(Comment comment) {
        return visibilityAuthors(comment).stream().anyMatch(User::isWithdrawalPending);
    }

    /** userIds 중 이 댓글이 안 보이는 사람. 차단은 양방향이라 작성자 쪽에서 한 번씩 조회해 쿼리 수가 인원수와 무관하다 */
    public Set<Long> hiddenFrom(Comment comment, Collection<Long> userIds) {
        Set<Long> hidden = new HashSet<>();
        for (Long authorId : ids(visibilityAuthors(comment))) {
            hidden.addAll(blockedAmong(authorId, userIds));
        }
        return hidden;
    }

    /** 이 중 한 명이라도 가려지면 댓글이 안 보이는 작성자들 */
    private List<User> visibilityAuthors(Comment comment) {
        List<User> authors = new ArrayList<>();
        authors.add(comment.getPost().getAuthor());
        authors.add(comment.getAuthor());
        if (comment.isReply()) {
            authors.add(comment.getParent().getAuthor());
        }
        return authors;
    }

    private Set<Long> ids(List<User> authors) {
        return authors.stream().map(User::getId).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** 내가 차단한 사람 한 페이지. beforeAt, beforeId가 없으면 첫 페이지 */
    public FollowPageDto getBlocks(Long userId, LocalDateTime beforeAt, Long beforeId) {
        PageRequest page = PageRequest.of(0, FollowPageDto.PAGE_SIZE);
        return FollowPageDto.of(beforeAt == null
                ? userBlockRepository.findBlocks(userId, page)
                : userBlockRepository.findBlocksBefore(userId, beforeAt, beforeId, page), photoUrls);
    }

    /** 탈퇴하는 사람이 낀 차단을 양방향 모두 지운다 */
    @Transactional
    public void deleteAllOf(Long userId) {
        userBlockRepository.deleteByBlockerId(userId);
        userBlockRepository.deleteByBlockedId(userId);
    }

    /** 받는 쪽이 순서를 가리는 버전. 차단한 회원의 행을 배타 잠금한 채 올려 같은 사람의 차단과 해제는 커밋 순서대로 커진다 */
    private long nextVersion(Long blockerId) {
        userRepository.increaseVersion(blockerId);
        return userRepository.findVersionById(blockerId);
    }

    private void requireOther(Long blockerId, Long targetId) {
        if (blockerId.equals(targetId)) {
            throw new IllegalArgumentException("자기 자신은 차단할 수 없습니다.");
        }
    }

    private NotFoundException userNotFound() {
        return new NotFoundException("유저를 찾을 수 없습니다.");
    }
}
