package com.example.sns.exception;

/** 사진 처리 차례가 시간 안에 오지 않았다. 더 받아 메모리를 넘기지 않고 503으로 알린다 */
public class ImageBusyException extends RuntimeException {

    public ImageBusyException() {
        super("사진을 올리는 요청이 많습니다. 잠시 후 다시 시도해 주세요.");
    }
}
