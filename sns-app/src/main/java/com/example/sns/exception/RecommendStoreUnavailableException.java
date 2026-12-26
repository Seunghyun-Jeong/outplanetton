package com.example.sns.exception;

/** 추천 목록을 두는 Redis를 쓰지 못했다. DB 오류와 섞이지 않게 Redis 호출에서만 던진다 */
public class RecommendStoreUnavailableException extends RuntimeException {
    public RecommendStoreUnavailableException(Throwable cause) {
        super(cause);
    }
}
