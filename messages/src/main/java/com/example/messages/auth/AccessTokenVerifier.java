package com.example.messages.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import java.security.PublicKey;
import java.util.Optional;

/**
 * 본 앱이 개인 키로 서명한 액세스 토큰을 공개 키로 확인한다.
 * 공개 키만 가진 쪽은 검증만 할 수 있고 토큰을 만들 수 없다.
 */
public class AccessTokenVerifier {
    private final JwtParser parser;

    public AccessTokenVerifier(PublicKey publicKey) {
        this.parser = Jwts.parser().verifyWith(publicKey).build();
    }

    public Optional<AccessToken> verify(String token) {
        try {
            Claims claims = parser.parseSignedClaims(token).getPayload();
            // 클레임이 없는 것은 이 값이 생기기 전에 발급한 토큰이다. 0으로 보지 않으면 배포하는 순간 모두 로그아웃된다
            Long tokenVersion = claims.get(TokenVersion.CLAIM, Long.class);
            return Optional.of(new AccessToken(claims.get("userId", Long.class),
                    tokenVersion == null ? 0 : tokenVersion));
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
