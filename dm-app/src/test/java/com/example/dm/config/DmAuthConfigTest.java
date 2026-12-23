package com.example.dm.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.jsonwebtoken.Jwts;
import java.security.KeyPairGenerator;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DmAuthConfigTest {

    @Test
    @DisplayName("2048비트보다 짧은 공개 키는 앱이 시작할 때 거부한다")
    void 짧은_키() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(1024);
        String shortKey = Base64.getEncoder().encodeToString(generator.generateKeyPair().getPublic().getEncoded());

        assertThatThrownBy(() -> new DmAuthConfig().accessTokenVerifier(shortKey))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("공개 키 자리에 개인 키를 넣으면 앱이 시작할 때 거부한다")
    void 개인_키는_거부한다() {
        String privateKey = Base64.getEncoder()
                .encodeToString(Jwts.SIG.RS256.keyPair().build().getPrivate().getEncoded());

        assertThatThrownBy(() -> new DmAuthConfig().accessTokenVerifier(privateKey))
                .isInstanceOf(java.security.GeneralSecurityException.class);
    }
}
