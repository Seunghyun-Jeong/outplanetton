package com.example.sns.service;

import com.example.sns.dto.AdminCommentDto;
import com.example.sns.dto.CommentDto;
import com.example.sns.dto.CommentUpdateRequest;
import com.example.sns.entity.Comment;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationType;
import com.example.messages.notification.NotificationEvent.DeletedTarget;
import com.example.messages.web.ForbiddenException;
import com.example.messages.web.NotFoundException;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import com.example.messages.web.TextContent;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CommentService {
    private final CommentRepository commentRepository;
    private final PostRepository postRepository;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final MentionService mentionService;
    private final UserBlockService userBlockService;

    /**
     * 댓글을 저장하고 새 댓글의 id를 돌려준다. 화면은 이 id로 방금 쓴 댓글만 받아 목록에 붙인다.
     * 알림 이벤트가 커밋 뒤에 처리되도록 트랜잭션으로 묶는다.
     */
    @Transactional
    public Long addComment(Long postId, CommentDto dto, String username) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));
        Post post = postRepository.findById(postId)
                .filter(found -> !userBlockService.isBlockedBetween(user.getId(), found.getAuthor().getId()))
                .orElseThrow(() -> new NotFoundException("게시글을 찾을 수 없습니다."));

        Comment parent = resolveParent(dto.getParentId(), post, user.getId());

        Comment comment = new Comment();
        comment.setPost(post);
        comment.setAuthor(user);
        comment.setContent(TextContent.require(dto.getContent(), Comment.MAX_CONTENT_LENGTH));
        comment.setParent(parent);
        comment.setCreatedAt(LocalDateTime.now());

        commentRepository.save(comment);

        // 댓글이 안 보이는 사람에게 알리면 알림 목록에서는 가려지고 배지만 오른다.
        // 댓글 작성자뿐 아니라 글 작성자, 원 댓글 작성자와의 차단도 보며, 글 작성자에게 가는 알림도 같다.
        Set<User> mentioned = collectMentionTargets(comment, parent, user);
        Set<Long> hidden = userBlockService.hiddenFrom(comment,
                Stream.concat(mentioned.stream(), Stream.of(post.getAuthor())).map(User::getId).toList());
        mentioned.removeIf(target -> hidden.contains(target.getId()));
        for (User target : mentioned) {
            eventPublisher.publishEvent(NotificationEvent.created(
                    target.getId(), user.getId(), NotificationType.MENTION, post.getId(), comment.getId()));
        }

        // 게시글 작성자에게 알림 (어떤 댓글인지도 함께 남긴다).
        // 이미 멘션으로 알림을 받는 사람이면 같은 댓글로 두 번 알리지 않는다.
        if (!mentioned.contains(post.getAuthor()) && !hidden.contains(post.getAuthor().getId())) {
            eventPublisher.publishEvent(NotificationEvent.created(
                    post.getAuthor().getId(), user.getId(), NotificationType.COMMENT, post.getId(), comment.getId()));
        }
        return comment.getId();
    }

    /**
     * 답글의 부모를 찾는다.
     *
     * 답글에 답글을 달면 새 단을 만들지 않고 같은 부모에 붙인다. 누구에게 답한 것인지는
     * 본문의 멘션이 알려주기 때문에 깊이를 늘릴 이유가 없고, 늘리면 화면이 좁은 곳에서
     * 들여쓰기가 감당이 안 된다.
     */
    private Comment resolveParent(Long parentId, Post post, Long writerId) {
        if (parentId == null) {
            return null;
        }

        // 답글을 가리켜도 그 답글의 작성자와 원 댓글 작성자를 모두 본다
        Comment parent = commentRepository.findById(parentId)
                .filter(found -> !userBlockService.hidesComment(writerId, found))
                .orElseThrow(() -> new NotFoundException("답글을 달 댓글을 찾을 수 없습니다."));

        if (!parent.getPost().getId().equals(post.getId())) {
            throw new IllegalArgumentException("다른 게시글의 댓글에는 답글을 달 수 없습니다.");
        }

        return parent.isReply() ? parent.getParent() : parent;
    }

    /**
     * 알림을 받을 사람들.
     *
     * 본문에 적힌 @아이디뿐 아니라 답글의 부모 작성자도 넣는다. 본문만 보고 판단하면,
     * 자동으로 채워진 멘션을 지우고 답글을 남겼을 때 정작 답을 받은 사람이 모르게 된다.
     * 자기 자신과 정지된 계정은 제외한다. 댓글이 안 보이는 사람은 부르는 쪽에서 뺀다.
     */
    private Set<User> collectMentionTargets(Comment comment, Comment parent, User author) {
        Set<User> targets = new LinkedHashSet<>();

        if (parent != null) {
            targets.add(parent.getAuthor());
        }
        targets.addAll(mentionService.findMentionedUsers(comment.getContent()));

        targets.removeIf(target -> target.getId().equals(author.getId()) || target.isSuspended());
        return targets;
    }

    public void updateComment(Long commentId, CommentUpdateRequest request, String username) {
        Comment comment = commentRepository.findById(commentId)
                .orElseThrow(() -> new NotFoundException("댓글을 찾을 수 없습니다."));

        if (!comment.getAuthor().getUsername().equals(username)) {
            throw new ForbiddenException("본인이 작성한 댓글만 수정할 수 있습니다.");
        }

        comment.setContent(TextContent.require(request.getContent(), Comment.MAX_CONTENT_LENGTH));
        comment.setUpdatedAt(LocalDateTime.now());
        commentRepository.save(comment);
    }

    public List<AdminCommentDto> getCommentsByUser(Long userId) {
        return commentRepository.findAdminCommentsByAuthor(userId);
    }

    @Transactional
    public void deleteComment(Long commentId, String username, String role) {
        Comment comment = commentRepository.findById(commentId)
                .orElseThrow(() -> new NotFoundException("댓글을 찾을 수 없습니다."));

        if (!comment.getAuthor().getUsername().equals(username) && !"ADMIN".equals(role)) {
            throw new ForbiddenException("댓글 삭제 권한이 없습니다.");
        }

        // 답글을 먼저 지운다. 부모가 없어진 답글은 누구에게 한 말인지 알 수 없다.
        // 엔티티의 컬렉션에 맡기지 않는 이유는, 답글이 별개의 요청으로 저장되다 보니
        // 부모가 들고 있는 목록이 비어 있는 채로 남아 실제와 어긋날 수 있기 때문이다.
        List<Comment> replies = commentRepository.findByParentId(commentId);
        if (!replies.isEmpty()) {
            commentRepository.deleteAll(replies);
        }

        commentRepository.delete(comment);

        replies.forEach(reply -> publishDeleted(reply.getId()));
        publishDeleted(commentId);
    }

    private void publishDeleted(Long commentId) {
        eventPublisher.publishEvent(NotificationEvent.targetDeleted(DeletedTarget.Kind.COMMENT, commentId));
    }
}
