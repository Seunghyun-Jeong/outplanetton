package com.example.messages.json;

/**
 * Kafka 메시지가 기대한 이벤트 JSON이 아니다. 다시 읽어도 같은 결과라 재시도하지 않고 바로 DLT로 보낸다.
 */
public class EventFormatException extends RuntimeException {

    public EventFormatException(String message, Throwable cause) {
        super(message, cause);
    }
}
