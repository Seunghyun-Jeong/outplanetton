package com.example.sns.support;

/** 업로드 형식 검사를 통과해야 하는 테스트가 같이 쓰는 사진 데이터 */
public final class TestImages {

    /** PNG 시그니처 8바이트 뒤에 아무 값. 그림으로 열리지는 않는다 */
    public static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3, 0, -1};

    private TestImages() {
    }
}
