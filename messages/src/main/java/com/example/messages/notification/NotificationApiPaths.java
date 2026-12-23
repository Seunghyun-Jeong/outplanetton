package com.example.messages.notification;

/** 본 앱이 부르고 알림 앱이 받는 내부 HTTP 주소. 알림 앱은 외부에 열지 않는다 */
public final class NotificationApiPaths {

    /** 최근 알림 목록(GET) */
    public static final String LIST = "/internal/users/{userId}/notifications";

    /** 안 읽은 알림 수(GET) */
    public static final String UNREAD_COUNT = LIST + "/unread-count";

    /** 전체 읽음 처리(POST) */
    public static final String READ = LIST + "/read";

    private NotificationApiPaths() {
    }
}
