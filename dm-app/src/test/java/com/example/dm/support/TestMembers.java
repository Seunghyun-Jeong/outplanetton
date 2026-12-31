package com.example.dm.support;

import com.example.dm.entity.DmMember;
import com.example.dm.repository.DmMemberRepository;
import com.example.dm.service.DmMemberService;
import com.example.messages.auth.AuthCookies;
import com.example.messages.auth.RsaKeys;
import com.example.messages.auth.TokenVersion;
import com.example.messages.member.MemberEvent;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import jakarta.servlet.http.Cookie;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.time.Duration;
import java.util.Date;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 테스트용 회원 사본과 로그인 쿠키. 운영에서 사본은 회원 이벤트로, 토큰은 본 앱의 로그인으로 생긴다.
 * 본 앱이 만든 토큰이 실제로 통하는지는 sns-app의 DmSplitTest가 확인한다.
 */
@Component
public class TestMembers {

    private final AtomicLong ids = new AtomicLong();
    private final DmMemberService dmMemberService;
    private final DmMemberRepository dmMemberRepository;
    private final PrivateKey privateKey;

    public TestMembers(DmMemberService dmMemberService, DmMemberRepository dmMemberRepository,
                       @Value("${test.jwt.private-key}") String privateKey) throws GeneralSecurityException {
        this.dmMemberService = dmMemberService;
        this.dmMemberRepository = dmMemberRepository;
        this.privateKey = RsaKeys.privateKey(privateKey, "test.jwt.private-key");
    }

    public DmMember create(String username) {
        Long id = ids.incrementAndGet();
        dmMemberService.apply(MemberEvent.of(id, 0, username, null, null, 0, false));
        return dmMemberRepository.findById(id).orElseThrow();
    }

    public Cookie cookie(DmMember member) {
        return cookie(member.getId(), member.getUsername(), Duration.ofMinutes(30));
    }

    public Cookie cookie(DmMember member, long tokenVersion) {
        return new Cookie(AuthCookies.ACCESS, token(member.getId(), member.getUsername(), Duration.ofMinutes(30))
                .claim(TokenVersion.CLAIM, tokenVersion)
                .signWith(privateKey, Jwts.SIG.RS256)
                .compact());
    }

    /** 유효 시간이 음수면 이미 만료된 토큰이다 */
    public Cookie cookie(Long userId, String username, Duration validity) {
        return new Cookie(AuthCookies.ACCESS, token(userId, username, validity)
                .signWith(privateKey, Jwts.SIG.RS256)
                .compact());
    }

    private static JwtBuilder token(Long userId, String username, Duration validity) {
        return Jwts.builder()
                .subject(username)
                .claim("userId", userId)
                .expiration(new Date(System.currentTimeMillis() + validity.toMillis()));
    }
}
