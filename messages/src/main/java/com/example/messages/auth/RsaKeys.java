package com.example.messages.auth;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/** 설정에 base64 한 줄로 적은 RSA 키 읽기. 본 앱은 개인 키를, DM 앱은 공개 키를 읽는다 */
public final class RsaKeys {

    private RsaKeys() {
    }

    public static RSAPrivateCrtKey privateKey(String base64Pkcs8, String property) throws GeneralSecurityException {
        return requireStrong((RSAPrivateCrtKey) KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64Pkcs8))), property);
    }

    public static RSAPublicKey publicKey(String base64X509, String property) throws GeneralSecurityException {
        return requireStrong((RSAPublicKey) KeyFactory.getInstance("RSA")
                .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64X509))), property);
    }

    // 짧은 키는 읽히기는 하고 첫 서명이나 검증에서야 실패하므로 시작할 때 막는다
    private static <K extends RSAKey> K requireStrong(K key, String property) {
        if (key.getModulus().bitLength() < 2048) {
            throw new IllegalStateException(property + "는 2048비트 이상의 RSA 키여야 합니다");
        }
        return key;
    }
}
