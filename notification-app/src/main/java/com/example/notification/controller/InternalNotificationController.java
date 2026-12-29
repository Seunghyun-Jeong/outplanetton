package com.example.notification.controller;

import com.example.messages.notification.NotificationApiPaths;
import com.example.messages.notification.NotificationItem;
import com.example.messages.notification.UnreadCountResponse;
import com.example.notification.service.NotificationService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 본 앱만 부르는 주소. 로그인 확인은 본 앱이 하고 여기는 넘겨받은 회원 id를 그대로 믿는다.
 * 그래서 앱을 127.0.0.1에만 연다(application.properties의 server.address). 쿠버네티스에서는 0.0.0.0에 열고
 * NetworkPolicy(k8s/base/network-policy.yaml)로 본 앱 파드만 닿게 한다.
 */
@RestController
@RequiredArgsConstructor
public class InternalNotificationController {

    private final NotificationService notificationService;

    @GetMapping(NotificationApiPaths.LIST)
    public List<NotificationItem> recent(@PathVariable Long userId) {
        return notificationService.getRecent(userId).stream()
                .map(n -> new NotificationItem(n.getId(), n.getType(), n.getActorId(), n.getPostId(), n.getCommentId(),
                        n.getCreatedAt(), n.isRead()))
                .toList();
    }

    @GetMapping(NotificationApiPaths.UNREAD_COUNT)
    public UnreadCountResponse unreadCount(@PathVariable Long userId) {
        return new UnreadCountResponse(notificationService.unreadCount(userId));
    }

    @PostMapping(NotificationApiPaths.READ)
    public void markAllAsRead(@PathVariable Long userId) {
        notificationService.markAllAsRead(userId);
    }
}
