package com.example.sns.service;

import com.example.sns.entity.Comment;
import com.example.sns.entity.User;
import com.example.messages.web.NotFoundException;
import com.example.sns.repository.CommentLikeRepository;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.UserRepository;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CommentLikeService {
    private final CommentRepository commentRepository;
    private final UserRepository userRepository;
    private final CommentLikeRepository commentLikeRepository;
    private final UserBlockService userBlockService;

    @Transactional
    public void like(Long commentId, String username) {
        User user = userRepository.lockByUsername(username);
        Comment comment = findComment(commentId);
        if (userBlockService.hidesComment(user.getId(), comment)) {
            throw commentNotFound();
        }
        commentLikeRepository.insertIgnore(user.getId(), comment.getId(), LocalDateTime.now());
    }

    @Transactional
    public void unlike(Long commentId, String username) {
        User user = userRepository.lockByUsername(username);
        Comment comment = findComment(commentId);
        commentLikeRepository.deleteByUserIdAndCommentId(user.getId(), comment.getId());
    }

    public long countLikes(Long commentId) {
        return commentLikeRepository.countByComment(findActiveComment(commentId));
    }

    public boolean hasUserLikedComment(Long commentId, String username) {
        User user = findUser(username);
        return commentLikeRepository.existsByCommentAndUser(findActiveComment(commentId), user);
    }

    /** 탈퇴 유예 때문에 안 보이는 댓글만 거른다. 좋아요 수와 여부는 차단 관계를 보지 않아 보는 사람 없이 확인한다 */
    private Comment findActiveComment(Long commentId) {
        Comment comment = findComment(commentId);
        if (userBlockService.hidesComment(null, comment)) {
            throw commentNotFound();
        }
        return comment;
    }

    private User findUser(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));
    }

    private Comment findComment(Long commentId) {
        return commentRepository.findById(commentId).orElseThrow(this::commentNotFound);
    }

    private NotFoundException commentNotFound() {
        return new NotFoundException("댓글을 찾을 수 없습니다.");
    }
}
