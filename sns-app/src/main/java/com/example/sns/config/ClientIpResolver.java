package com.example.sns.config;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;

/**
 * 요청을 보낸 클라이언트의 IP. X-Forwarded-For는 아무나 꾸며 보낼 수 있어, 연결한 상대가 믿는 프록시일 때만 읽는다.
 *
 * server.forward-headers-strategy를 쓰지 않는 이유: 켜면 포트 헤더까지 반영돼 쿠버네티스에서 WebSocket 출처 검사가
 * 403을 준다(k8s/의 local, server kustomization.yaml).
 */
@Component
public class ClientIpResolver {

    private final List<IpAddressMatcher> trustedProxies;

    public ClientIpResolver(@Value("${client-ip.trusted-proxies}") List<String> trustedProxies) {
        this.trustedProxies = trustedProxies.stream().map(IpAddressMatcher::new).toList();
    }

    public String resolve(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (trustedProxies.stream().noneMatch(proxy -> proxy.matches(remote))) {
            return remote;
        }
        List<String> headers = Collections.list(request.getHeaders("X-Forwarded-For"));
        if (headers.isEmpty()) {
            return remote;
        }
        // 맨 오른쪽만 프록시가 붙인 값이다. 로컬 nginx는 헤더를 덮어쓰지만 NGINX Gateway Fabric은 브라우저가 보낸 값 뒤에
        // 실제 IP를 붙이므로($proxy_add_x_forwarded_for), 왼쪽 값은 브라우저가 꾸밀 수 있다
        String last = headers.get(headers.size() - 1);
        return last.substring(last.lastIndexOf(',') + 1).trim();
    }
}
