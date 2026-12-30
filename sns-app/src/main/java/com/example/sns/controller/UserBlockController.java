package com.example.sns.controller;

import com.example.sns.config.MyUserDetails;
import com.example.sns.dto.FollowPageDto;
import com.example.sns.service.UserBlockService;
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
@RequestMapping("/api/users")
public class UserBlockController {
    private final UserBlockService userBlockService;

    @PutMapping("/{userId}/block")
    public ResponseEntity<?> block(@PathVariable Long userId, @AuthenticationPrincipal MyUserDetails user) {
        userBlockService.block(user.getUserId(), userId);
        return ResponseEntity.ok(Map.of("blocked", true));
    }

    @DeleteMapping("/{userId}/block")
    public ResponseEntity<?> unblock(@PathVariable Long userId, @AuthenticationPrincipal MyUserDetails user) {
        userBlockService.unblock(user.getUserId(), userId);
        return ResponseEntity.ok(Map.of("blocked", false));
    }

    /** 내가 차단한 사람 한 페이지. 다음 페이지는 받은 마지막 사람의 followedAt, followId를 넘겨 받는다 */
    @GetMapping("/me/blocks")
    public ResponseEntity<FollowPageDto> getBlocks(@RequestParam(required = false)
                                                   @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime beforeAt,
                                                   @RequestParam(required = false) Long beforeId,
                                                   @AuthenticationPrincipal MyUserDetails user) {
        return ResponseEntity.ok(userBlockService.getBlocks(user.getUserId(), beforeAt, beforeId));
    }
}
