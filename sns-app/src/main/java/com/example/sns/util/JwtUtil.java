package com.example.sns.util;

import com.example.messages.auth.TokenVersion;
import io.jsonwebtoken.Jwts;
import java.security.interfaces.RSAPrivateCrtKey;
import java.time.Duration;
import java.util.Date;
import org.springframework.stereotype.Component;

/** 액세스 토큰 발급. 검증은 AccessTokenVerifier가 한다 */
@Component
public class JwtUtil {
    /**
     * 액세스 토큰 수명.
     * 만료되면 리프레시 토큰으로 자동 재발급되므로 짧아도 사용자가 다시 로그인할 일은 없다.
     * 짧을수록 토큰이 새어나갔을 때 쓸 수 있는 시간도 짧아진다.
     */
    public static final Duration VALIDITY = Duration.ofMinutes(30);

    private final RSAPrivateCrtKey privateKey;

    public JwtUtil(RSAPrivateCrtKey privateKey) {
        this.privateKey = privateKey;
    }

    public String generateToken(Long userId, String username, String role, long tokenVersion) {
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + VALIDITY.toMillis());

        return Jwts.builder()
                // 본 앱은 회원 id로 인증하지만, 롤링 배포 중에는 옛 서버가 새 토큰의 닉네임을 읽으므로 남긴다
                .subject(username)
                .claim("userId", userId)
                .claim("role", role)
                .claim(TokenVersion.CLAIM, tokenVersion)
                .issuedAt(now)
                .expiration(expiryDate)
                // 알고리즘을 생략하면 jjwt가 키 길이에 따라 RS384, RS512를 고른다
                .signWith(privateKey, Jwts.SIG.RS256)
                .compact();
    }
}
