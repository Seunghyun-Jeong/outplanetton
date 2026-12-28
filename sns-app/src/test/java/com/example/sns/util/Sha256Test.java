package com.example.sns.util;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class Sha256Test {

    @Test
    @DisplayName("저장해 둔 리프레시 토큰 해시를 계속 찾을 수 있게 결과가 SHA-256 16진수 소문자 그대로다")
    void 알려진_값() {
        assertThat(Sha256.hex("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
