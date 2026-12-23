package com.example.sns.storage;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sns.entity.User;
import com.example.sns.repository.PostRepository;
import com.example.sns.support.S3TestContainer;
import com.example.sns.support.TestImages;
import com.example.sns.support.TestUsers;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/** 업로드는 보낸 Content-Type이 아니라 파일 앞부분으로 형식을 정한다 */
@SpringBootTest
@AutoConfigureMockMvc
@ContextConfiguration(initializers = S3TestContainer.class)
@Transactional
class ImageUploadTest {

    private static final byte[] SVG =
            "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes(ISO_8859_1);
    private static final byte[] JPEG = "\u00FF\u00D8\u00FF\u00E0photo".getBytes(ISO_8859_1);

    @Autowired MockMvc mockMvc;
    @Autowired TestUsers testUsers;
    @Autowired PostRepository postRepository;

    private User user;

    @BeforeEach
    void setUp() {
        user = testUsers.create("imgupload");
    }

    static Stream<Arguments> 거절할_파일() {
        return Stream.of(
                Arguments.of("SVG", "image/svg+xml", SVG),
                Arguments.of("Content-Type을 image/png로 속인 SVG", "image/png", SVG),
                Arguments.of("WebP가 아닌 RIFF", "image/webp", "RIFF0000WAVEfmt ".getBytes(ISO_8859_1)),
                Arguments.of("시그니처보다 짧은 파일", "image/png", "RIF".getBytes(ISO_8859_1)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("거절할_파일")
    @DisplayName("JPEG, PNG, GIF, WebP가 아니면 400이고 글이 저장되지 않는다")
    void 다른_형식은_400(String name, String contentType, byte[] bytes) throws Exception {
        upload(contentType, bytes)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("JPEG, PNG, GIF, WebP 사진만 올릴 수 있습니다."));

        assertThat(postRepository.countByAuthor_Id(user.getId())).isZero();
    }

    static Stream<Arguments> 허용할_파일() {
        return Stream.of(
                Arguments.of("JPEG", "image/jpeg", JPEG, "image/jpeg"),
                Arguments.of("PNG", "image/png", TestImages.PNG, "image/png"),
                Arguments.of("GIF87a", "image/gif", "GIF87aphoto".getBytes(ISO_8859_1), "image/gif"),
                Arguments.of("GIF89a", "image/gif", "GIF89aphoto".getBytes(ISO_8859_1), "image/gif"),
                Arguments.of("WebP", "image/webp", "RIFF0000WEBPVP8 ".getBytes(ISO_8859_1), "image/webp"),
                Arguments.of("image/png로 보낸 JPEG", "image/png", JPEG, "image/jpeg"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("허용할_파일")
    @DisplayName("허용 형식은 저장되고 파일 내용으로 판별한 Content-Type으로 열린다")
    void 허용_형식은_저장되고_열린다(String name, String sent, byte[] bytes, String detected) throws Exception {
        mockMvc.perform(get(uploadedUrl(sent, bytes)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, detected))
                .andExpect(content().bytes(bytes));
    }

    @Test
    @DisplayName("사진 응답에는 스크립트 실행과 MIME 스니핑을 막는 헤더가 붙는다")
    void 사진_응답의_보안_헤더() throws Exception {
        mockMvc.perform(get(uploadedUrl("image/png", TestImages.PNG)))
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; sandbox"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
    }

    @Test
    @DisplayName("글 작성 응답의 사진 주소는 사진 호스트이고 DB에는 /uploads/파일명만 남는다")
    void 글_작성_응답의_사진_주소() throws Exception {
        String imageUrl = uploadedUrl("image/png", TestImages.PNG);

        assertThat(imageUrl).startsWith("http://img.test/uploads/post_");
        assertThat(postRepository.findByAuthorIdWithAuthor(user.getId())).singleElement()
                .satisfies(post -> assertThat("http://img.test" + post.getImageUrl()).isEqualTo(imageUrl));
    }

    @Test
    @DisplayName("프로필 사진 변경 응답의 주소는 사진 호스트이고 DB에는 /uploads/파일명만 남는다")
    void 프로필_사진_변경_응답의_주소() throws Exception {
        String changed = mockMvc.perform(multipart("/api/users/profile-image")
                        .file(new MockMultipartFile("profileImage", "a.png", "image/png", TestImages.PNG))
                        .cookie(testUsers.cookie(user)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String imageUrl = new ObjectMapper().readTree(changed).get("imageUrl").asText();

        assertThat(imageUrl).startsWith("http://img.test/uploads/profile_");
        assertThat("http://img.test" + user.getProfileImageUrl()).isEqualTo(imageUrl);
    }

    private ResultActions upload(String contentType, byte[] bytes) throws Exception {
        return mockMvc.perform(multipart("/api/posts")
                .file(new MockMultipartFile("image", "a.png", contentType, bytes))
                .param("content", "사진 글")
                .cookie(testUsers.cookie(user)));
    }

    private String uploadedUrl(String contentType, byte[] bytes) throws Exception {
        String created = upload(contentType, bytes)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return new ObjectMapper().readTree(created).get("imageUrl").asText();
    }
}
