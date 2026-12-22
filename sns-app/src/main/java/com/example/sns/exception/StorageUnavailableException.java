package com.example.sns.exception;

/** 사진 저장소에 닿지 못했거나 오류 응답을 받았다. 사진 없이 저장하지 않고 503으로 알린다 */
public class StorageUnavailableException extends RuntimeException {

    public StorageUnavailableException(Throwable cause) {
        super("사진을 저장하거나 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.", cause);
    }
}
