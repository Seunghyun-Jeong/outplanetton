package com.example.messages.auth;

/**
 * 토큰 버전. 비밀번호를 바꾸면 회원의 버전이 올라가고, 그 전에 발급한 액세스 토큰과 리프레시 토큰은 무효다.
 * 발급(본 앱)과 검증(본 앱, DM 앱)이 같이 쓴다.
 */
public final class TokenVersion {

    /** 액세스 토큰의 클레임 이름 */
    public static final String CLAIM = "tokenVersion";

    private TokenVersion() {
    }

    // "다르면"이 아니라 "낮으면"이다. DM 앱의 회원 사본은 Kafka로 늦게 따라와, 방금 새로 받은 토큰이 사본보다 높을 수 있다
    public static boolean isOutdated(long tokenVersion, long memberTokenVersion) {
        return tokenVersion < memberTokenVersion;
    }
}
