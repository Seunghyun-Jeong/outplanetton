package com.example.sns.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 원문을 그대로 저장하면 안 되는 값(리프레시 토큰, 로그인 아이디)을 대신할 해시 */
public final class Sha256 {

    private Sha256() {
    }

    public static String hex(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256은 모든 자바 구현이 제공하므로 여기로 올 일은 없다
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", e);
        }
    }
}
