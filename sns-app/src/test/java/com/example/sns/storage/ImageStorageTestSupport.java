package com.example.sns.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.example.sns.entity.User;
import com.example.sns.support.S3TestContainer;
import com.example.sns.support.TestImages;
import com.example.sns.support.TestUsers;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 사진을 글로 올리고 저장된 것을 받아 디코딩해 보는 테스트의 공통 준비 */
@SpringBootTest
@AutoConfigureMockMvc
@ContextConfiguration(initializers = S3TestContainer.class)
@Transactional
abstract class ImageStorageTestSupport {

    @Autowired MockMvc mockMvc;
    @Autowired TestUsers testUsers;

    User user;

    @BeforeEach
    void createUser() {
        user = testUsers.create("imageuser");
    }

    static void assertSize(BufferedImage image, int width, int height) {
        assertThat(image.getWidth()).isEqualTo(width);
        assertThat(image.getHeight()).isEqualTo(height);
    }

    MockHttpServletResponse upload(byte[] bytes) throws Exception {
        return mockMvc.perform(multipart("/api/posts")
                        .file(new MockMultipartFile("image", "a", "image/png", bytes))
                        .param("content", "사진 글")
                        .cookie(testUsers.cookie(user)))
                .andReturn().getResponse();
    }

    String uploadPost(byte[] bytes) throws Exception {
        MockHttpServletResponse response = upload(bytes);
        assertThat(response.getStatus()).as(response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        return new ObjectMapper().readTree(response.getContentAsString()).get("imageUrl").asText();
    }

    BufferedImage image(String url) throws Exception {
        return TestImages.decode(download(url).getContentAsByteArray());
    }

    MockHttpServletResponse download(String url) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(get(url.substring("http://img.test".length())))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return response;
    }
}
