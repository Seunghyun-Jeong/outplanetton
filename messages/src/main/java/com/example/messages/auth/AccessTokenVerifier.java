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
            return Optional.of(new AccessToken(claims.get("userId", Long.class), claims.getSubject()));
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
