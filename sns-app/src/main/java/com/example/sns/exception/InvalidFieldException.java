package com.example.sns.exception;

import lombok.Getter;

/** 요청 DTO의 검증으로는 알 수 없고 처리해 봐야 아는 입력 오류. 화면은 field의 입력란 옆에 보인다 */
@Getter
public class InvalidFieldException extends RuntimeException {
    private final String field;

    public InvalidFieldException(String field, String message) {
        super(message);
        this.field = field;
    }
}
