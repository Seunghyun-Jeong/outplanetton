package com.example.sns.controller;

import com.example.sns.config.MyUserDetails;
import com.example.sns.dto.FollowPageDto;
import com.example.sns.service.FollowService;
import java.time.LocalDateTime;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/users/{userId}")
public class FollowController {
    private final FollowService followService;

    /** 팔로우와 취소를 나눠, 같은 요청이 여러 번 가도 결과가 같다 */
    @PutMapping("/follow")
    public ResponseEntity<?> follow(@PathVariable Long userId,
                                    @AuthenticationPrincipal MyUserDetails user) {
        followService.follow(user.getUserId(), userId);
        return followResult(userId, true);
    }

    @DeleteMapping("/follow")
    public ResponseEntity<?> unfollow(@PathVariable Long userId,
                                      @AuthenticationPrincipal MyUserDetails user) {
        followService.unfollow(user.getUserId(), userId);
        return followResult(userId, false);
    }

    private ResponseEntity<?> followResult(Long userId, boolean following) {
        return ResponseEntity.ok(Map.of(
                "following", following,
                "followerCount", followService.countFollowers(userId)
        ));
    }

    /** 나를 팔로우하는 사람 한 묶음. 다음 묶음은 받은 마지막 사람의 followedAt, followId를 넘겨 받는다 */
    @GetMapping("/followers")
    public ResponseEntity<FollowPageDto> getFollowers(@PathVariable Long userId,
                                                      @RequestParam(required = false)
                                                      @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime beforeAt,
                                                      @RequestParam(required = false) Long beforeId,
                                                      @AuthenticationPrincipal MyUserDetails user) {
        return ResponseEntity.ok(followService.getFollowers(userId, viewerId(user), beforeAt, beforeId));
    }

    /** 내가 팔로우하는 사람 한 묶음 */
    @GetMapping("/following")
    public ResponseEntity<FollowPageDto> getFollowingList(@PathVariable Long userId,
                                                          @RequestParam(required = false)
                                                          @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime beforeAt,
                                                          @RequestParam(required = false) Long beforeId,
                                                          @AuthenticationPrincipal MyUserDetails user) {
        return ResponseEntity.ok(followService.getFollowingList(userId, viewerId(user), beforeAt, beforeId));
    }

    /** 팔로워 / 팔로잉 수 + 내가 팔로우 중인지 (비로그인도 조회 가능) */
    @GetMapping("/follow")
    public ResponseEntity<?> getFollowInfo(@PathVariable Long userId,
                                           @AuthenticationPrincipal MyUserDetails user) {
        Long currentUserId = viewerId(user);
        if (followService.hidesFollows(userId, currentUserId)) {
            return ResponseEntity.ok(Map.of("followerCount", 0, "followingCount", 0, "following", false));
        }

        return ResponseEntity.ok(Map.of(
                "followerCount", followService.countFollowers(userId),
                "followingCount", followService.countFollowing(userId),
                "following", followService.isFollowing(currentUserId, userId)
        ));
    }

    private Long viewerId(MyUserDetails user) {
        return user != null ? user.getUserId() : null;
    }
}
