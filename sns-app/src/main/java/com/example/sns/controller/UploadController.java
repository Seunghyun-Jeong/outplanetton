package com.example.sns.controller;

import com.example.sns.exception.StorageUnavailableException;
import com.example.sns.service.FileStorageService;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

/** 업로드된 사진(/uploads/파일명)을 저장소에서 읽어 그대로 내보낸다 */
@RestController
@RequiredArgsConstructor
public class UploadController {

    private final FileStorageService fileStorageService;

    // 통째로 메모리에 올리지 않고 스트리밍한다. StreamingResponseBody는 요청 스레드 대신 작은 비동기 풀을 타서 쓰지 않는다
    @GetMapping("/uploads/{filename}")
    public void get(@PathVariable String filename, HttpServletResponse response) throws IOException {
        try (ResponseInputStream<GetObjectResponse> photo = fileStorageService.open(filename)) {
            response.setContentType(photo.response().contentType());
            response.setContentLengthLong(photo.response().contentLength());
            // 같은 주소의 내용은 바뀌지 않는다. 저장소에서 읽은 뒤에 붙여야 404, 503이 캐시되지 않는다
            response.setHeader(HttpHeaders.CACHE_CONTROL, "public, max-age=31536000, immutable");
            // 형식 검사 전에 올라갔거나 다른 경로로 저장소에 들어간 SVG를 주소로 직접 열어도 스크립트가 실행되지 않게 한다.
            // img 태그로 보여 주는 사진에는 영향이 없다
            response.setHeader("Content-Security-Policy", "default-src 'none'; sandbox");
            try {
                photo.transferTo(response.getOutputStream());
            } catch (IOException e) {
                // 브라우저가 끊었으면 남은 내용을 마저 읽지 않고 저장소 연결을 버린다
                photo.abort();
                if (response.isCommitted()) {
                    // 이미 나간 응답은 Content-Length보다 짧게 끊겨서 브라우저가 완성된 사진으로 캐시하지 않는다
                    throw e;
                }
                // 위에서 붙인 헤더가 남으면 오류 응답이 1년 캐시된다
                response.reset();
                throw new StorageUnavailableException(e);
            }
        }
    }
}
