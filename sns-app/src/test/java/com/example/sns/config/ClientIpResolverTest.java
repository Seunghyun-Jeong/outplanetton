package com.example.sns.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientIpResolverTest {

    private final ClientIpResolver resolver = new ClientIpResolver(List.of("127.0.0.1/32", "::1/128", "10.244.0.0/16"));

    @Test
    @DisplayName("믿는 프록시가 보낸 X-Forwarded-For는 맨 오른쪽 값을 읽는다")
    void 믿는_프록시면_맨_오른쪽_값() {
        assertThat(resolver.resolve(request("127.0.0.1", "1.1.1.1, 203.0.113.7"))).isEqualTo("203.0.113.7");
        assertThat(resolver.resolve(request("0:0:0:0:0:0:0:1", "203.0.113.7"))).isEqualTo("203.0.113.7");
        assertThat(resolver.resolve(request("10.244.3.4", "2001:db8::1"))).isEqualTo("2001:db8::1");
    }

    @Test
    @DisplayName("믿지 않는 상대가 보낸 X-Forwarded-For는 무시하고 연결 IP를 쓴다")
    void 믿지_않는_상대의_헤더는_무시() {
        assertThat(resolver.resolve(request("192.168.0.9", "203.0.113.7"))).isEqualTo("192.168.0.9");
    }

    @Test
    @DisplayName("헤더가 여러 줄이면 마지막 줄의 마지막 값을 읽는다")
    void 헤더가_여러_줄이면_마지막_값() {
        MockHttpServletRequest request = request("127.0.0.1", "1.1.1.1");
        request.addHeader("X-Forwarded-For", "2.2.2.2, 203.0.113.7");

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.7");
    }

    @Test
    @DisplayName("헤더가 없으면 연결 IP를 쓴다")
    void 헤더가_없으면_연결_IP() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");

        assertThat(resolver.resolve(request)).isEqualTo("127.0.0.1");
    }

    private MockHttpServletRequest request(String remoteAddr, String forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        request.addHeader("X-Forwarded-For", forwardedFor);
        return request;
    }
}
