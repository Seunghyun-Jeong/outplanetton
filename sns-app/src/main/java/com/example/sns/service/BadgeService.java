package com.example.sns.service;

import com.example.sns.client.NotificationClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 헤더의 알림 배지 숫자(안 읽은 알림)의 주인.
 *
 * 알림 배지 신호를 받았을 때와 화면이 알림 수를 물을 때 모두 이것만 부른다. 알림이 생기거나 지워졌다는 신호는
 * 알림 앱이 PushPublisher로 직접 내고, 받는 사람의 세션이 있는 서버가 이 클래스로 센다(PushSubscriber).
 * 알림 수는 알림 앱에 묻는다. 지금은 인덱스로 바로 세지만, 사용자가 많아져 카운터를 따로 저장하게 되면
 * 알림 앱과 여기 안쪽만 바꾸면 되도록 부르는 쪽은 숫자를 어떻게 구하는지 모르게 둔다.
 * DM 배지 숫자는 DM 앱이 세고 브라우저가 직접 묻는다.
 */
@Service
@RequiredArgsConstructor
public class BadgeService {

    private final NotificationClient notificationClient;

    /** 안 읽은 알림 수. 알림 앱을 부르므로 실패하면 NotificationUnavailableException */
    public long unreadNotifications(Long userId) {
        return notificationClient.unreadCount(userId);
    }
}
