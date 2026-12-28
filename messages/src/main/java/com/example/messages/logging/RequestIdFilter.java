package com.example.messages.logging;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 요청 ID를 응답 헤더로 돌려준다. 로그에 붙이는 일은 RequestIdListener가 한다.
 * 가장 먼저 실행해야 인증 필터(Security, DmAuthFilter)가 바로 끝내는 401, 403 응답에도 헤더가 있다.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        response.setHeader(RequestId.HEADER, RequestId.of(request));
        filterChain.doFilter(request, response);
    }
}
