package com.example.messages.web;

import org.springframework.beans.factory.annotation.Value;

/**
 * DB의 /uploads/파일명을 화면과 API로 내보낼 주소로 바꾼다. 본 앱과 DM 앱이 @Import로 등록해 쓴다.
 *
 * 사진 호스트를 서비스와 나눠, 사진 파일 안의 스크립트가 실행돼도 우리 쿠키와 API를 쓰지 못하게 한다(nginx.conf).
 * 응답을 만들 때만 붙이고 DB와 회원 이벤트에는 /uploads/파일명만 둔다. 호스트가 바뀌어도 데이터를 고치지 않는다.
 */
public class PhotoUrls {

    private final String baseUrl;

    public PhotoUrls(@Value("${photo.base-url}") String baseUrl) {
        // 빈 값이면 서비스 호스트 기준의 상대 주소가 나가 사진이 조용히 깨진다
        if (baseUrl.isBlank()) {
            throw new IllegalStateException("photo.base-url이 비어 있습니다.");
        }
        this.baseUrl = baseUrl;
    }

    /** 사진이 없으면 null. 화면이 기본 프로필 사진을 쓴다 */
    public String of(String path) {
        return path == null || path.isEmpty() ? null : baseUrl + path;
    }
}
