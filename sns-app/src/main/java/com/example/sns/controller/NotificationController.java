package com.example.sns.controller;

import com.example.sns.client.NotificationClient;
import com.example.sns.config.MyUserDetails;
import com.example.sns.service.BadgeService;
import com.example.sns.service.NotificationListService;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/notifications")
public class NotificationController {
    private final NotificationClient notificationClient;
    private final NotificationListService notificationListService;
    private final BadgeService badgeService;

    /** 최근 알림 목록 */
    @GetMapping
    public ResponseEntity<?> getNotifications(@AuthenticationPrincipal MyUserDetails user) {
        return ResponseEntity.ok(Map.of("notifications", notificationListService.getRecent(user.getUserId())));
    }

    /**
     * 안 읽은 알림 수 (헤더 배지).
     *
     * 화면이 페이지를 연 뒤와, 실시간 연결이 끊겼다 다시 이어졌을 때 부른다. 알림 앱이 느려져도 페이지가 늦어지지
     * 않게 헤더는 이 숫자를 서버에서 그리지 않는다. 알림 앱에 닿지 못하면 503이다.
     * 로그인하지 않은 사람에게는 0을 준다. 탈퇴한 계정의 토큰은 인증 필터에서 걸러져 여기까지 로그인한 채로 오지 않는다.
     */
    @GetMapping("/unread-count")
    public ResponseEntity<?> getUnreadCount(@AuthenticationPrincipal MyUserDetails user) {
        if (user == null) {
            return ResponseEntity.ok(Map.of("count", 0));
        }
        return ResponseEntity.ok(Map.of("count", badgeService.unreadNotifications(user.getUserId())));
    }

    /** 전체 읽음 처리 */
    @PostMapping("/read")
    public ResponseEntity<?> markAllAsRead(@AuthenticationPrincipal MyUserDetails user) {
        notificationClient.markAllAsRead(user.getUserId());
        return ResponseEntity.ok(Map.of("message", "읽음 처리되었습니다."));
    }
}
