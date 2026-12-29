package com.example.sns.config;

import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 브라우저가 접속하는 서비스 주소(service.base-url)를 해석하는 한 곳. 잘못 적으면 서버가 뜨지 않는다 */
@Component
public class ServiceUrl {

    private final boolean https;
    private final String origin;

    public ServiceUrl(@Value("${service.base-url}") String baseUrl) {
        URI uri = URI.create(baseUrl);
        https = "https".equalsIgnoreCase(uri.getScheme());
        if (!https && !"http".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            throw new IllegalArgumentException("service.base-url은 http나 https 주소여야 합니다: " + baseUrl);
        }
        origin = uri.getScheme() + "://" + uri.getRawAuthority();
    }

    public boolean isHttps() {
        return https;
    }

    /** 브라우저의 Origin 헤더와 같은 모양(scheme://host[:port]) */
    public String origin() {
        return origin;
    }
}
