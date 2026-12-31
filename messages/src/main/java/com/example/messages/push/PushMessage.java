package com.example.messages.push;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.LocalDateTime;

/**
 * 서버들 사이에 Redis로 오가는 푸시 한 건. 모든 서버가 받고, 받는 사람의 세션이 있는 서버만 소켓으로 보낸다.
 *
 * 배지는 숫자가 아니라 "다시 세라"는 신호만 싣는다. 숫자를 발행하는 쪽에서 세면 받는 사람이 접속하지 않았어도
 * 매번 쿼리가 나가고, 커밋 전 값을 셀 수도 있다. 알림 수는 세션이 있는 서버가 세고(본 앱의 PushSubscriber),
 * DM 수는 그 서버가 신호를 브라우저에 넘겨 브라우저가 DM 앱에 묻는다.
 *
 * @param content 내용 종류일 때 클라이언트에게 그대로 보낼 JSON. 배지 신호에는 없다
 * @param occurredAt 알림 배지 신호일 때 알림이 생긴 시각. 알림 푸시 지연을 잴 때 쓴다. 알림이 지워져서 보내는 신호에는 없다
 * @param publishedAt 발행한 시각. 발행부터 소켓 전송까지의 지연을 잰다. 서버끼리 시계 차이만큼 오차가 있다
 */
public record PushMessage(Long userId, Kind kind, JsonNode content, LocalDateTime occurredAt, Instant publishedAt) {

    /** 모든 서버가 구독하는 Redis 채널 */
    public static final String CHANNEL = "push-messages";

    public enum Kind {
        NOTIFICATION_BADGE,
        CHAT_BADGE,
        CONTENT,
        /** 받는 사람의 소켓을 모두 닫는다. 비밀번호를 바꾸거나 탈퇴를 요청했을 때 */
        CLOSE_SOCKETS
    }

    public static PushMessage notificationBadge(Long userId, LocalDateTime occurredAt) {
        return new PushMessage(userId, Kind.NOTIFICATION_BADGE, null, occurredAt, Instant.now());
    }

    public static PushMessage chatBadge(Long userId) {
        return new PushMessage(userId, Kind.CHAT_BADGE, null, null, Instant.now());
    }

    public static PushMessage closeSockets(Long userId) {
        return new PushMessage(userId, Kind.CLOSE_SOCKETS, null, null, Instant.now());
    }

    public static PushMessage content(Long userId, JsonNode content) {
        return new PushMessage(userId, Kind.CONTENT, content, null, Instant.now());
    }
}
