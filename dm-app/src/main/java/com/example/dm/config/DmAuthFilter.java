package com.example.dm.config;

import com.example.dm.entity.DmMember;
import com.example.dm.repository.DmMemberRepository;
import com.example.messages.auth.AccessToken;
import com.example.messages.auth.AccessTokenVerifier;
import com.example.messages.auth.AuthCookies;
import com.example.messages.auth.AuthFailureMessages;
import com.example.messages.auth.TokenVersion;
import com.example.messages.web.JsonErrorWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * DM API의 로그인 확인. 모든 API가 로그인 필수이고 권한 구분이 없어 필터 하나로 한다. 통과하면 회원 id를 요청에 담는다.
 *
 * 토큰만 보면 정지되거나 탈퇴한 사람, 비밀번호 변경 전의 토큰이 만료될 때까지 DM을 보낼 수 있어 본인의 사본도 확인한다.
 * 401을 받은 브라우저는 본 앱에서 토큰을 갱신하고 다시 보낸다(dmFetch.js).
 */
@RequiredArgsConstructor
public class DmAuthFilter extends OncePerRequestFilter {

    public static final String USER_ID = "dm.userId";

    private final AccessTokenVerifier accessTokenVerifier;
    private final DmMemberRepository dmMemberRepository;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Optional<AccessToken> token = accessTokenVerifier.verify(AuthCookies.read(request, AuthCookies.ACCESS));
        if (token.isEmpty()) {
            JsonErrorWriter.write(response, HttpServletResponse.SC_UNAUTHORIZED, AuthFailureMessages.LOGIN_REQUIRED);
            return;
        }

        Optional<DmMember> member = dmMemberRepository.findById(token.get().userId());
        if (member.isEmpty()) {
            // 통과시키면 반영이 실패한 회원은 정지돼도 계속 보낼 수 있고, 401을 주면 소용없는 갱신이 일어난다
            JsonErrorWriter.write(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "잠시 후 다시 시도해 주세요.");
            return;
        }
        if (member.get().isWithdrawn()
                || TokenVersion.isOutdated(token.get().tokenVersion(), member.get().getTokenVersion())) {
            JsonErrorWriter.write(response, HttpServletResponse.SC_UNAUTHORIZED, AuthFailureMessages.LOGIN_REQUIRED);
            return;
        }
        if (member.get().isSuspended()) {
            JsonErrorWriter.write(response, HttpServletResponse.SC_FORBIDDEN, AuthFailureMessages.SUSPENDED);
            return;
        }

        request.setAttribute(USER_ID, member.get().getId());
        filterChain.doFilter(request, response);
    }
}
