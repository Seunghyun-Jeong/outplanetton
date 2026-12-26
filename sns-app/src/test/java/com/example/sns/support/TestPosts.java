package com.example.sns.support;

import com.example.sns.entity.Post;
import com.example.sns.entity.PostLike;
import com.example.sns.entity.User;
import com.example.sns.repository.PostLikeRepository;
import com.example.sns.repository.PostRepository;
import java.time.LocalDateTime;
import org.springframework.stereotype.Component;

/**
 * 테스트용 게시글.
 *
 * 테스트 클래스마다 따로 만들면 게시글 필드가 바뀔 때 전부 고쳐야 하므로 여기 한 곳에 둔다.
 */
@Component
public class TestPosts {

    private final PostRepository postRepository;

    private final PostLikeRepository postLikeRepository;

    public TestPosts(PostRepository postRepository, PostLikeRepository postLikeRepository) {
        this.postRepository = postRepository;
        this.postLikeRepository = postLikeRepository;
    }

    public void like(User user, Post post, LocalDateTime likedAt) {
        PostLike like = new PostLike();
        like.setUser(user);
        like.setPost(post);
        like.setLikedAt(likedAt);
        postLikeRepository.save(like);
    }

    public Post create(User author) {
        return create(author, "글");
    }

    public Post create(User author, String content) {
        return create(author, content, LocalDateTime.now());
    }

    public Post create(User author, String content, LocalDateTime createdAt) {
        Post post = new Post();
        post.setAuthor(author);
        post.setContent(content);
        post.setImageUrl("/uploads/test.png");
        post.setCreatedAt(createdAt);
        return postRepository.save(post);
    }
}
