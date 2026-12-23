package com.example.sns.storage;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sns.support.S3TestContainer;
import java.net.URI;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;

/** DB에 저장돼 있는 /uploads/파일명 주소가 저장소로 옮긴 뒤에도 그대로 열리는지 */
@SpringBootTest
@AutoConfigureMockMvc
@ContextConfiguration(initializers = S3TestContainer.class)
class UploadUrlTest {

    @Autowired MockMvc mockMvc;
    @Autowired S3Client s3;

    @Test
    @DisplayName("옛 파일명 그대로 옮긴 사진이 로그인 없이 열리고 오래 캐시된다")
    void 옛_주소가_로그인_없이_열린다() throws Exception {
        byte[] photo = {(byte) 0x89, 'P', 'N', 'G', 7, 7, 7};
        String name = "post_75_1786549111290.png";
        s3.putObject(r -> r.bucket("sns-uploads").key(name).contentType("image/png"), RequestBody.fromBytes(photo));
        try {
            mockMvc.perform(get("/uploads/" + name))
                    .andExpect(status().isOk())
                    .andExpect(content().bytes(photo))
                    .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/png"))
                    .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, photo.length))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "public, max-age=31536000, immutable"));
        } finally {
            s3.deleteObject(r -> r.bucket("sns-uploads").key(name));
        }
    }

    /*
     * 앞단(nginx.conf)은 서비스 호스트의 /uploads/를 막지만 /uploads;x/ 는 다른 경로로 보고 넘긴다.
     * Tomcat은 ;x를 떼고 사진을 찾으므로, 앱(Spring Security 방화벽)이 세미콜론을 거절해야 차단이 뚫리지 않는다
     */
    @Test
    @DisplayName("세미콜론을 끼운 사진 경로는 400")
    void 세미콜론_경로는_400() throws Exception {
        mockMvc.perform(get(URI.create("/uploads;x/post_0_0.png")))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("없는 사진은 404이고 오래 캐시되지 않는다")
    void 없는_사진은_404() throws Exception {
        mockMvc.perform(get("/uploads/post_0_0.png"))
                .andExpect(status().isNotFound())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, Matchers.not(Matchers.containsString("immutable"))));
    }
}
