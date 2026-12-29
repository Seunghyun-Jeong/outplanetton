package com.example.sns.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletResponse;

class ServiceUrlTest {

    @Test
    @DisplayName("WebSocket에 허용할 출처는 scheme, host, port만 쓴다")
    void 출처() {
        assertThat(new ServiceUrl("https://sns.example.com/").origin()).isEqualTo("https://sns.example.com");
        assertThat(new ServiceUrl("http://127.0.0.1:30080").origin()).isEqualTo("http://127.0.0.1:30080");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "sns.example.com", "localhost:8000", "ftp://sns.example.com", "https:///path"})
    @DisplayName("http나 https 주소가 아니면 만들 수 없다")
    void 잘못된_주소(String baseUrl) {
        assertThatThrownBy(() -> new ServiceUrl(baseUrl)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("http 주소면 쿠키에 Secure를 붙이지 않아 로컬에서 로그인이 유지된다")
    void http면_Secure가_아니다() {
        MockHttpServletResponse response = new MockHttpServletResponse();

        new AuthTokenIssuer(null, null, new ServiceUrl("http://localhost:8000")).clear(response);

        assertThat(response.getHeaders("Set-Cookie")).hasSize(2)
                .allSatisfy(cookie -> assertThat(cookie).doesNotContain("Secure"));
    }
}
