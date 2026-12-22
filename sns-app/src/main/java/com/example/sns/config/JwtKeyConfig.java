package com.example.sns.config;

import com.example.messages.auth.AccessTokenVerifier;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 액세스 토큰 서명 키. 설정에는 개인 키 하나만 두고 공개 키는 거기서 계산해, 두 키의 짝이 어긋날 수 없게 한다 */
@Configuration
public class JwtKeyConfig {

    @Bean
    RSAPrivateCrtKey jwtPrivateKey(@Value("${jwt.private-key}") String base64Pkcs8) throws GeneralSecurityException {
        RSAPrivateCrtKey key = (RSAPrivateCrtKey) KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64Pkcs8)));
        // 짧은 키는 읽히기는 하고 첫 로그인의 서명에서야 실패하므로 시작할 때 막는다
        if (key.getModulus().bitLength() < 2048) {
            throw new IllegalStateException("jwt.private-key는 2048비트 이상의 RSA 키여야 합니다");
        }
        return key;
    }

    @Bean
    AccessTokenVerifier accessTokenVerifier(RSAPrivateCrtKey jwtPrivateKey) throws GeneralSecurityException {
        return new AccessTokenVerifier(KeyFactory.getInstance("RSA")
                .generatePublic(new RSAPublicKeySpec(jwtPrivateKey.getModulus(), jwtPrivateKey.getPublicExponent())));
    }
}
