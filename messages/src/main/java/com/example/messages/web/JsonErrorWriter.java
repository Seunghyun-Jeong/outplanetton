package com.example.messages.web;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;

/** 컨트롤러에 닿기 전(서블릿 필터, 인증 실패)에 ApiExceptionHandler와 같은 모양의 오류 본문을 쓴다 */
public final class JsonErrorWriter {

    private JsonErrorWriter() {
    }

    public static void write(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"message\":\"" + message + "\"}");
    }
}
