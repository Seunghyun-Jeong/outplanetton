package com.example.sns.exception;

/** 알림 앱에 닿지 못했거나 제때 답을 받지 못했다. 0건이나 빈 목록으로 바꾸지 않고 503으로 알린다 */
public class NotificationUnavailableException extends RuntimeException {

    public NotificationUnavailableException(Throwable cause) {
        super("알림을 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.", cause);
    }
}
