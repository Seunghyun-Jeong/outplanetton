package com.example.sns.service;

import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.PostBookmarkRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 글 저장과 취소. 글쓴이에게 알리지 않아 이벤트가 없다. 저장 목록은 PostService.getBookmarks */
@Service
@RequiredArgsConstructor
public class PostBookmarkService {
    private final PostRepository postRepository;
    private final UserRepository userRepository;
    private final PostBookmarkRepository postBookmarkRepository;
    private final UserBlockService userBlockService;

    @Transactional
    public void bookmark(Long postId, String username) {
        User user = userRepository.lockByUsername(username);
        Post post = postRepository.require(postId);
        userBlockService.requireVisible(user.getId(), post);
        postBookmarkRepository.insertIgnore(user.getId(), post.getId(), LocalDateTime.now());
    }

    /** 차단 관계가 되기 전에 저장한 것도 지울 수 있어야 해서 차단은 확인하지 않는다 */
    @Transactional
    public void unbookmark(Long postId, String username) {
        User user = userRepository.lockByUsername(username);
        postBookmarkRepository.deleteByUserIdAndPostId(user.getId(), postRepository.require(postId).getId());
    }
}
