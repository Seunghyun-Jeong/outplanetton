package com.example.messages.auth;

import static org.assertj.core.api.Assertions.assertThat;

import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.Base64;
import java.util.Date;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AccessTokenVerifierTest {

    private final KeyPair keys = Jwts.SIG.RS256.keyPair().build();
    private final AccessTokenVerifier verifier = new AccessTokenVerifier(keys.getPublic());

    private JwtBuilder token(long expiresInMillis) {
        return Jwts.builder()
                .subject("alice")
                .claim("userId", 7L)
                .expiration(new Date(System.currentTimeMillis() + expiresInMillis));
    }

    private String signed(KeyPair signer, long expiresInMillis) {
        return token(expiresInMillis).signWith(signer.getPrivate(), Jwts.SIG.RS256).compact();
    }

    @Test
    @DisplayName("정상 토큰이면 회원 id를 돌려준다")
    void 정상_토큰() {
        assertThat(verifier.verify(signed(keys, 60_000))).contains(new AccessToken(7L, 0));
    }

    @Test
    @DisplayName("tokenVersion 클레임이 있으면 그 값을 돌려주고, 낮은 값만 무효로 본다")
    void 토큰_버전() {
        String token = token(60_000).claim(TokenVersion.CLAIM, 3).signWith(keys.getPrivate(), Jwts.SIG.RS256).compact();

        assertThat(verifier.verify(token)).contains(new AccessToken(7L, 3));
        assertThat(TokenVersion.isOutdated(1, 2)).isTrue();
        assertThat(TokenVersion.isOutdated(2, 2)).isFalse();
        assertThat(TokenVersion.isOutdated(3, 2)).isFalse();
    }

    @Test
    @DisplayName("다른 개인 키로 서명한 토큰은 거부한다")
    void 다른_키로_서명() {
        assertThat(verifier.verify(signed(Jwts.SIG.RS256.keyPair().build(), 60_000))).isEmpty();
    }

    @Test
    @DisplayName("payload를 바꾼 토큰은 거부한다")
    void 바꾼_payload() {
        String[] parts = signed(keys, 60_000).split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        String tampered = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.replace("alice", "admin").getBytes(StandardCharsets.UTF_8));

        assertThat(verifier.verify(parts[0] + "." + tampered + "." + parts[2])).isEmpty();
    }

    @Test
    @DisplayName("만료된 토큰은 거부한다")
    void 만료된_토큰() {
        assertThat(verifier.verify(signed(keys, -60_000))).isEmpty();
    }

    @Test
    @DisplayName("공개 키를 HMAC 비밀 키로 써서 HS256으로 서명한 위조 토큰은 거부한다")
    void 알고리즘_혼동_공격() {
        String forged = token(60_000)
                .signWith(Keys.hmacShaKeyFor(keys.getPublic().getEncoded()), Jwts.SIG.HS256)
                .compact();

        assertThat(verifier.verify(forged)).isEmpty();
    }

    @Test
    @DisplayName("서명이 없는(alg none) 토큰은 거부한다")
    void 서명_없는_토큰() {
        assertThat(verifier.verify(token(60_000).compact())).isEmpty();
    }

    @Test
    @DisplayName("null이나 형식이 깨진 문자열은 거부한다")
    void 잘못된_문자열() {
        assertThat(verifier.verify(null)).isEmpty();
        assertThat(verifier.verify("")).isEmpty();
        assertThat(verifier.verify("not-a-token")).isEmpty();
        assertThat(verifier.verify("a.b.c")).isEmpty();
    }
}
