package com.example.sns.controller;

import com.example.sns.config.MyUserDetails;
import com.example.sns.service.PostBookmarkService;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/posts/{postId}/bookmark")
public class PostBookmarkController {
    private final PostBookmarkService postBookmarkService;

    @PutMapping
    public ResponseEntity<?> bookmark(@PathVariable Long postId,
                                      @AuthenticationPrincipal MyUserDetails user) {
        postBookmarkService.bookmark(postId, user.getUsername());
        return ResponseEntity.ok(Map.of("bookmarked", true));
    }

    @DeleteMapping
    public ResponseEntity<?> unbookmark(@PathVariable Long postId,
                                        @AuthenticationPrincipal MyUserDetails user) {
        postBookmarkService.unbookmark(postId, user.getUsername());
        return ResponseEntity.ok(Map.of("bookmarked", false));
    }
}
