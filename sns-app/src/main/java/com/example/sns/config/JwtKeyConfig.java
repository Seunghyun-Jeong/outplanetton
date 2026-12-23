package com.example.sns.config;

import com.example.messages.auth.AccessTokenVerifier;
import com.example.messages.auth.RsaKeys;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.RSAPublicKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 액세스 토큰 서명 키. 설정에는 개인 키 하나만 두고 공개 키는 거기서 계산해, 두 키의 짝이 어긋날 수 없게 한다 */
@Configuration
public class JwtKeyConfig {

    @Bean
    RSAPrivateCrtKey jwtPrivateKey(@Value("${jwt.private-key}") String base64Pkcs8) throws GeneralSecurityException {
        return RsaKeys.privateKey(base64Pkcs8, "jwt.private-key");
    }

    @Bean
    AccessTokenVerifier accessTokenVerifier(RSAPrivateCrtKey jwtPrivateKey) throws GeneralSecurityException {
        return new AccessTokenVerifier(KeyFactory.getInstance("RSA")
                .generatePublic(new RSAPublicKeySpec(jwtPrivateKey.getModulus(), jwtPrivateKey.getPublicExponent())));
    }
}
