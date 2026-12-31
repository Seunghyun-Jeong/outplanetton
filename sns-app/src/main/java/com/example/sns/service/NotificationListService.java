package com.example.sns.service;

import com.example.sns.dto.NotificationDto;
import com.example.messages.notification.NotificationItem;
import com.example.messages.notification.NotificationType;
import com.example.messages.web.PhotoUrls;
import com.example.sns.client.NotificationClient;
import com.example.sns.entity.Comment;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;

/**
 * 알림 목록 화면에 줄 형태를 만든다. 알림 앱은 id만 주므로 회원, 글, 댓글의 지금 값을 본 앱이 여기서 붙인다.
 * DB를 읽기 전에 알림 앱을 부르고, 전체를 트랜잭션으로 묶지 않는다(응답을 기다리는 동안 커넥션을 쥐지 않으려고).
 */
@Service
@RequiredArgsConstructor
public class NotificationListService {
    private final NotificationClient notificationClient;
    private final UserRepository userRepository;
    private final PostRepository postRepository;
    private final CommentRepository commentRepository;
    private final PhotoUrls photoUrls;
    private final UserBlockService userBlockService;

    public List<NotificationDto> getRecent(Long userId) {
        List<NotificationItem> notifications = notificationClient.recent(userId);

        // 알림마다 조회하지 않고 id를 모아 종류별로 한 번씩 조회한다
        Map<Long, Post> posts = findByIds(postRepository, notifications, NotificationItem::postId, Post::getId);
        Map<Long, Comment> comments = findComments(notifications);

        // 보낸 사람과 글 작성자를 한 번에 읽는다. 글 작성자를 post.getAuthor()에서 읽으면 작성자마다 쿼리가 나간다
        List<Long> userIds = Stream.concat(
                        notifications.stream().map(NotificationItem::actorId),
                        posts.values().stream().map(post -> post.getAuthor().getId()))
                .distinct().toList();
        Map<Long, User> users = userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        Set<Long> blocked = userBlockService.blockedAmong(userId, userIds);

        return notifications.stream()
                // 지워진 대상의 알림은 삭제 이벤트가 반영되기 전까지 남아 있을 수 있다
                .filter(n -> users.containsKey(n.actorId())
                        && (n.postId() == null || posts.containsKey(n.postId()))
                        && (n.commentId() == null || comments.containsKey(n.commentId())))
                .filter(n -> !users.get(n.actorId()).isSuspended())   // 정지된 유저의 알림은 가린다
                // 탈퇴 유예 중인 사람이 보낸 알림과 그 사람의 글을 가리키는 알림은 가린다
                .filter(n -> !users.get(n.actorId()).isWithdrawalPending()
                        && (n.postId() == null
                                || !users.get(posts.get(n.postId()).getAuthor().getId()).isWithdrawalPending()))
                // 화면에서 안 보이는 댓글(원 댓글 작성자가 유예 중인 답글 포함)의 알림은 내용이 새지 않게 가린다
                .filter(n -> n.commentId() == null || !userBlockService.hiddenByWithdrawal(comments.get(n.commentId())))
                // 차단 관계인 사람의 알림과, 다른 사람이 보냈어도 그 사람의 글을 가리키는 알림은 가린다
                .filter(n -> !blocked.contains(n.actorId())
                        && (n.postId() == null || !blocked.contains(posts.get(n.postId()).getAuthor().getId())))
                .map(n -> toDto(n, users.get(n.actorId()), posts.get(n.postId()), comments.get(n.commentId())))
                .toList();
    }

    private Map<Long, Comment> findComments(List<NotificationItem> notifications) {
        List<Long> ids = notifications.stream()
                .map(NotificationItem::commentId).filter(Objects::nonNull).distinct().toList();
        // 빈 목록이어도 Map.of()가 아닌 맵을 돌려준다. 팔로우 알림의 null id로 get을 한다
        List<Comment> found = ids.isEmpty() ? List.of() : commentRepository.findAllWithAuthorsByIdIn(ids);
        return found.stream().collect(Collectors.toMap(Comment::getId, Function.identity()));
    }

    private <T> Map<Long, T> findByIds(JpaRepository<T, Long> repository, List<NotificationItem> notifications,
                                       Function<NotificationItem, Long> targetId, Function<T, Long> id) {
        List<Long> ids = notifications.stream().map(targetId).filter(Objects::nonNull).distinct().toList();
        // 빈 id 목록이면 findAllById는 쿼리를 보내지 않는다. 팔로우 알림의 null id로 get을 하므로 Map.of()는 쓰지 않는다
        return repository.findAllById(ids).stream().collect(Collectors.toMap(id, Function.identity()));
    }

    /** post와 comment는 가리키는 것이 없는 종류의 알림이면 null */
    private NotificationDto toDto(NotificationItem n, User actor, Post post, Comment comment) {
        return new NotificationDto(
                n.id(),
                n.type().name(),
                actor.getUsername(),
                actor.getId(),
                photoUrls.of(actor.getProfileImageUrl()),
                n.postId(),
                post != null ? photoUrls.thumbnail(post.getImageUrl()) : null,
                comment != null ? comment.getContent() : null,
                toMessage(n.type()),
                n.createdAt().toString(),
                n.read()
        );
    }

    private String toMessage(NotificationType type) {
        return switch (type) {
            case FOLLOW -> "회원님을 팔로우하기 시작했습니다.";
            case POST_LIKE -> "회원님의 게시글을 좋아합니다.";
            case COMMENT -> "회원님의 게시글에 댓글을 남겼습니다.";
            case MENTION -> "댓글에서 회원님을 언급했습니다.";
        };
    }
}
