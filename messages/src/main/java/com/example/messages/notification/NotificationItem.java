package com.example.messages.notification;

import java.time.LocalDateTime;

/**
 * 알림 앱의 목록 조회 응답 한 건. id만 담는다. 이름, 사진, 댓글 내용은 본 앱이 붙인다.
 * postId와 commentId는 가리키는 것이 없는 종류면 null.
 */
public record NotificationItem(
        Long id,
        NotificationType type,
        Long actorId,
        Long postId,
        Long commentId,
        LocalDateTime createdAt,
        boolean read
) {
}
