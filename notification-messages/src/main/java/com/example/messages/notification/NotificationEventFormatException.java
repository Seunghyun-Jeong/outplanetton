package com.example.messages.notification;

/**
 * Kafka 메시지가 알림 이벤트 JSON이 아니다. 다시 읽어도 같은 결과라 재시도하지 않고 바로 DLT로 보낸다.
 */
public class NotificationEventFormatException extends RuntimeException {

    public NotificationEventFormatException(String message, Throwable cause) {
        super(message, cause);
    }
}
