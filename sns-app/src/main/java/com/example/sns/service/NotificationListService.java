package com.example.sns.service;

import com.example.sns.dto.NotificationDto;
import com.example.sns.entity.Comment;
import com.example.sns.entity.Notification;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;

/**
 * 알림 목록 화면에 줄 형태를 만든다. 알림에는 id만 있어서 회원, 글, 댓글의 지금 값을 본 앱이 여기서 붙인다.
 * NotificationService에 두지 않는 이유는 알림 쪽을 별도 앱으로 떼어 낼 때 이 조립은 본 앱에 남아야 해서다.
 */
@Service
@RequiredArgsConstructor
public class NotificationListService {
    private final NotificationService notificationService;
    private final UserRepository userRepository;
    private final PostRepository postRepository;
    private final CommentRepository commentRepository;

    public List<NotificationDto> getRecent(Long userId) {
        List<Notification> notifications = notificationService.getRecent(userId);

        // 알림마다 조회하지 않고 id를 모아 종류별로 한 번씩 조회한다
        Map<Long, User> actors = findByIds(userRepository, notifications, Notification::getActorId, User::getId);
        Map<Long, Post> posts = findByIds(postRepository, notifications, Notification::getPostId, Post::getId);
        Map<Long, Comment> comments =
                findByIds(commentRepository, notifications, Notification::getCommentId, Comment::getId);

        return notifications.stream()
                // 지워진 대상의 알림은 삭제 이벤트가 반영되기 전까지 남아 있을 수 있다
                .filter(n -> actors.containsKey(n.getActorId())
                        && (n.getPostId() == null || posts.containsKey(n.getPostId()))
                        && (n.getCommentId() == null || comments.containsKey(n.getCommentId())))
                .filter(n -> !actors.get(n.getActorId()).isSuspended())   // 정지된 유저의 알림은 가린다
                .map(n -> toDto(n, actors.get(n.getActorId()), posts.get(n.getPostId()), comments.get(n.getCommentId())))
                .toList();
    }

    private <T> Map<Long, T> findByIds(JpaRepository<T, Long> repository, List<Notification> notifications,
                                       Function<Notification, Long> targetId, Function<T, Long> id) {
        List<Long> ids = notifications.stream().map(targetId).filter(Objects::nonNull).distinct().toList();
        // 빈 id 목록이면 findAllById는 쿼리를 보내지 않는다. 팔로우 알림의 null id로 get을 하므로 Map.of()는 쓰지 않는다
        return repository.findAllById(ids).stream().collect(Collectors.toMap(id, Function.identity()));
    }

    /** post와 comment는 가리키는 것이 없는 종류의 알림이면 null */
    private NotificationDto toDto(Notification n, User actor, Post post, Comment comment) {
        return new NotificationDto(
                n.getId(),
                n.getType().name(),
                actor.getUsername(),
                actor.getId(),
                actor.getProfileImageUrl(),
                n.getPostId(),
                post != null ? post.getImageUrl() : null,
                comment != null ? comment.getContent() : null,
                toMessage(n.getType()),
                n.getCreatedAt().toString(),
                n.isRead()
        );
    }

    private String toMessage(Notification.Type type) {
        return switch (type) {
            case FOLLOW -> "회원님을 팔로우하기 시작했습니다.";
            case POST_LIKE -> "회원님의 게시글을 좋아합니다.";
            case COMMENT -> "회원님의 게시글에 댓글을 남겼습니다.";
            case MENTION -> "댓글에서 회원님을 언급했습니다.";
        };
    }
}
