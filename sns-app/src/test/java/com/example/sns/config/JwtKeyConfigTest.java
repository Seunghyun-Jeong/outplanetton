package com.example.sns.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.KeyPairGenerator;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class JwtKeyConfigTest {

    @Test
    @DisplayName("2048비트보다 짧은 개인 키는 앱이 시작할 때 거부한다")
    void 짧은_키() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(1024);
        String shortKey = Base64.getEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded());

        assertThatThrownBy(() -> new JwtKeyConfig().jwtPrivateKey(shortKey))
                .isInstanceOf(IllegalStateException.class);
    }
}
