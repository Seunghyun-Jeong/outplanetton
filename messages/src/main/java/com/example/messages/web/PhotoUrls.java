package com.example.messages.web;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;

/**
 * DB의 /uploads/파일명을 화면과 API로 내보낼 주소로 바꾼다. 본 앱과 DM 앱이 @Import로 등록해 쓴다.
 *
 * 사진 호스트를 서비스와 나눠, 사진 파일 안의 스크립트가 실행돼도 우리 쿠키와 API를 쓰지 못하게 한다(nginx.conf).
 * 응답을 만들 때만 붙이고 DB와 회원 이벤트에는 /uploads/파일명만 둔다. 호스트가 바뀌어도 데이터를 고치지 않는다.
 */
public class PhotoUrls {

    // 게시글 사진의 파일명 규칙. 큰 사진(DB에 적는 것)은 base_1600, 썸네일은 base_640이고,
    // 움직이는 GIF 글은 base가 _gif로 끝나며 그 이름이 GIF 파일이다. 저장(FileStorageService)도 이 상수를 쓴다
    public static final String LARGE = "_1600";
    public static final String THUMBNAIL = "_640";
    public static final String GIF = "_gif";

    private final String baseUrl;

    public PhotoUrls(@Value("${photo.base-url}") String baseUrl) {
        // 빈 값이면 서비스 호스트 기준의 상대 주소가 나가 사진이 조용히 깨진다
        if (baseUrl.isBlank()) {
            throw new IllegalStateException("photo.base-url이 비어 있습니다.");
        }
        this.baseUrl = baseUrl;
    }

    /** DB에 적은 주소 하나에 딸린, 저장소에 있는 모든 파일의 주소. 큰 사진 규칙이 아닌 것(옛 사진, 프로필)은 그 파일 하나 */
    public static List<String> files(String path) {
        if (!path.endsWith(LARGE)) {
            return List.of(path);
        }
        String base = path.substring(0, path.length() - LARGE.length());
        return base.endsWith(GIF)
                ? List.of(path, base + THUMBNAIL, base)
                : List.of(path, base + THUMBNAIL);
    }

    /** 사진이 없으면 null. 화면이 기본 프로필 사진을 쓴다 */
    public String of(String path) {
        return path == null || path.isEmpty() ? null : baseUrl + path;
    }

    /** 게시글 사진의 썸네일. 썸네일 없이 올라간 사진은 원래 주소 그대로 */
    public String thumbnail(String path) {
        if (path == null || !path.endsWith(LARGE)) {
            return of(path);
        }
        return of(path.substring(0, path.length() - LARGE.length()) + THUMBNAIL);
    }

    /** 게시글의 움직이는 GIF. 없으면 null */
    public String gif(String path) {
        if (path == null || !path.endsWith(GIF + LARGE)) {
            return null;
        }
        return of(path.substring(0, path.length() - LARGE.length()));
    }
}
