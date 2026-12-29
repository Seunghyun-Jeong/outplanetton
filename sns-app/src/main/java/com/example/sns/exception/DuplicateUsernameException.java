package com.example.sns.exception;

/** 가입하려는 아이디가 이미 있는 경우. 화면이 아이디 입력란 옆에 보이도록 다른 잘못된 요청과 구분한다 */
public class DuplicateUsernameException extends IllegalArgumentException {
    public DuplicateUsernameException() {
        super("이미 존재하는 ID입니다.");
    }
}
