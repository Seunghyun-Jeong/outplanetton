package com.example.messages.auth;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

/** 인증 쿠키 읽기와 두 앱이 함께 읽는 액세스 토큰 쿠키의 이름. 굽는 것은 본 앱의 AuthTokenIssuer만 한다 */
public final class AuthCookies {

    public static final String ACCESS = "JWT_TOKEN";

    private AuthCookies() {
    }

    /** 이름이 같은 쿠키의 값. 없으면 null */
    public static String read(HttpServletRequest request, String name) {
        if (request.getCookies() == null) {
            return null;
        }
        for (Cookie cookie : request.getCookies()) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }
}
