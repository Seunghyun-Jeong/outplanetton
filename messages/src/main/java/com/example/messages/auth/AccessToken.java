package com.example.messages.auth;

/** 검증을 통과한 액세스 토큰의 주인 */
public record AccessToken(long userId, long tokenVersion) {
}
