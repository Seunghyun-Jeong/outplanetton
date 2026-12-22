package com.example.sns.service;

import com.example.sns.repository.ChatMessageRepository;
import com.example.messages.push.PushPublisher;
import com.example.sns.client.NotificationClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 헤더 배지 숫자(안 읽은 알림, 안 읽은 DM)의 주인.
 *
 * 본 앱에서 숫자를 세는 곳과 DM 배지를 밀어주라는 신호를 내는 곳을 여기 한 곳에 둔다. 헤더를 그릴 때,
 * DM이 오가거나 읽힐 때, 알림 배지 신호를 받았을 때, 화면이 알림 수를 물을 때 모두 이것만 부른다.
 * 알림이 생기거나 지워졌다는 신호는 알림 앱이 PushPublisher로 직접 낸다.
 * 푸시는 숫자가 아니라 "다시 세라"는 신호를 Redis로 발행하고(PushPublisher), 받는 사람의 세션이 있는 서버가
 * 이 클래스의 세기 메서드로 센다(PushSubscriber). 알림 수는 알림 앱에 묻는다. 지금은 인덱스로 바로 세지만, 사용자가 많아져 카운터를 따로
 * 저장하게 되면 이 클래스 안쪽만 바꾸면 되도록 부르는 쪽은 숫자를 어떻게 구하는지 모르게 둔다.
 */
@Service
@RequiredArgsConstructor
public class BadgeService {

    private final NotificationClient notificationClient;
    private final ChatMessageRepository chatMessageRepository;
    private final PushPublisher pushPublisher;

    /** 안 읽은 알림 수. 알림 앱을 부르므로 실패하면 NotificationUnavailableException */
    public long unreadNotifications(Long userId) {
        return notificationClient.unreadCount(userId);
    }

    /** 상대가 보냈고 내가 아직 안 읽은 DM 수 */
    public long unreadChats(Long userId) {
        return chatMessageRepository.countTotalUnread(userId);
    }

    /** DM 배지를 다시 세어 밀어주라는 신호를 낸다. 접속하지 않았으면 어느 서버도 세지 않는다 */
    public void pushChatBadge(Long userId) {
        pushPublisher.chatBadge(userId);
    }
}
