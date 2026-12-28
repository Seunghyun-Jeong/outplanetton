package com.example.messages.logging;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.ServletRequestEvent;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;

class RequestIdFilterTest {

    private static final String VALID = "0123456789abcdef0123456789abcdef";

    private final RequestIdListener listener = new RequestIdListener();

    @Test
    @DisplayName("형식이 맞는 헤더는 이어받아 MDC와 응답 헤더에 같은 값을 쓰고, 요청이 끝나면 MDC를 비운다")
    void 올바른_헤더는_이어받는다() throws Exception {
        assertThat(handle(VALID)).isEqualTo(VALID);
    }

    @Test
    @DisplayName("헤더가 없거나 형식이 다르면 새로 만든다")
    void 형식이_다르면_새로_만든다() throws Exception {
        for (String header : new String[]{null, "", VALID.toUpperCase(), VALID.substring(1), VALID + "0",
                VALID.substring(1) + " ", VALID.substring(1) + "\n", VALID + "\r\n forged log line",
                "g" + VALID.substring(1)}) {
            assertThat(handle(header)).as("%s", header).matches("[0-9a-f]{32}").isNotEqualTo(header);
        }
        assertThat(List.of(handle(null), handle(null))).doesNotHaveDuplicates();
    }

    /** 리스너와 필터를 Tomcat이 부르는 순서로 거치고, 응답 헤더에 온 ID를 돌려준다 */
    private String handle(String header) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (header != null) {
            request.addHeader("X-Request-Id", header);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        ServletRequestEvent event = new ServletRequestEvent(new MockServletContext(), request);

        listener.requestInitialized(event);
        String inMdc = MDC.get("http.request.id");
        new RequestIdFilter().doFilter(request, response, new MockFilterChain());
        listener.requestDestroyed(event);

        assertThat(response.getHeader("X-Request-Id")).isEqualTo(inMdc);
        assertThat(MDC.get("http.request.id")).isNull();
        return inMdc;
    }
}
