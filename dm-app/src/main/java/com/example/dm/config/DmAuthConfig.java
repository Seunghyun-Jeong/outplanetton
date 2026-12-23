package com.example.dm.config;

import com.example.dm.repository.DmMemberRepository;
import com.example.messages.auth.AccessTokenVerifier;
import com.example.messages.auth.RsaKeys;
import java.security.GeneralSecurityException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** DM 앱은 공개 키만 받는다. 토큰을 검증만 하고 만들 수 없다 */
@Configuration
public class DmAuthConfig {

    @Bean
    AccessTokenVerifier accessTokenVerifier(@Value("${jwt.public-key}") String base64X509)
            throws GeneralSecurityException {
        return new AccessTokenVerifier(RsaKeys.publicKey(base64X509, "jwt.public-key"));
    }

    @Bean
    FilterRegistrationBean<DmAuthFilter> dmAuthFilter(AccessTokenVerifier verifier, DmMemberRepository members) {
        FilterRegistrationBean<DmAuthFilter> registration =
                new FilterRegistrationBean<>(new DmAuthFilter(verifier, members));
        registration.addUrlPatterns("/api/chats/*");
        return registration;
    }
}
