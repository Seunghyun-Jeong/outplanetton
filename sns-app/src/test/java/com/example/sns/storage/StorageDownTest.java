package com.example.sns.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sns.entity.User;
import com.example.sns.repository.PhotoDeletionRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.FileStorageService;
import com.example.sns.service.PhotoDeletionService;
import com.example.sns.support.TestImages;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import com.example.sns.support.TestWithdrawals;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

/** 저장소가 멈춘 상태. 테스트 설정의 저장소 주소가 리슨하는 프로세스가 없는 포트라 그대로 쓴다 */
@SpringBootTest
@AutoConfigureMockMvc
class StorageDownTest {

    @Autowired
    private TestWithdrawals testWithdrawals;

    @Autowired MockMvc mockMvc;
    @Autowired TestUsers testUsers;
    @Autowired UserRepository userRepository;
    @Autowired PostRepository postRepository;
    @Autowired TestPosts testPosts;
    @Autowired PhotoDeletionService photoDeletionService;
    @Autowired PhotoDeletionRepository photoDeletionRepository;
    @MockitoSpyBean FileStorageService fileStorageService;

    private User user;

    @BeforeEach
    void setUp() {
        user = testUsers.create("nostorage");
        user.setProfileImageUrl("/uploads/before.png");
        userRepository.save(user);
    }

    @AfterEach
    void cleanUp() {
        userRepository.deleteById(user.getId());
        photoDeletionRepository.deleteAll();
    }

    @Test
    @DisplayName("저장소가 멈춰도 글 삭제는 성공하고 지울 사진은 남는다")
    void 글_삭제는_성공한다() throws Exception {
        Long postId = testPosts.create(user).getId();

        mockMvc.perform(delete("/api/posts/" + postId).cookie(testUsers.cookie(user)))
                .andExpect(status().isOk());
        photoDeletionService.deletePending();

        assertThat(postRepository.existsById(postId)).isFalse();
        assertThat(photoDeletionRepository.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("저장소가 멈춰도 탈퇴는 성공하고 지울 사진은 남는다")
    void 탈퇴는_성공한다() throws Exception {
        testPosts.create(user);

        mockMvc.perform(delete("/api/users/me").cookie(testUsers.cookie(user)))
                .andExpect(status().isOk());
        testWithdrawals.requestedDaysAgo(user, User.WITHDRAWAL_GRACE_PERIOD.toDays() + 1);
        testWithdrawals.purge(user);
        photoDeletionService.deletePending();

        // 글 사진과 프로필 사진
        assertThat(photoDeletionRepository.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("저장소가 멈추면 글 올리기는 503이고 글이 저장되지 않는다")
    void 글이_저장되지_않는다() throws Exception {
        mockMvc.perform(multipart("/api/posts")
                        .file(new MockMultipartFile("image", "a.png", "image/png", TestImages.PNG))
                        .param("content", "사진 글")
                        .cookie(testUsers.cookie(user)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").isNotEmpty());

        assertThat(postRepository.countByAuthor_Id(user.getId())).isZero();
    }

    @Test
    @DisplayName("저장소가 멈추면 프로필 사진 변경은 503이고 기존 사진이 남는다")
    void 프로필_사진이_그대로다() throws Exception {
        mockMvc.perform(multipart("/api/users/profile-image")
                        .file(new MockMultipartFile("profileImage", "a.png", "image/png", TestImages.PNG))
                        .cookie(testUsers.cookie(user)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").isNotEmpty());

        assertThat(userRepository.findById(user.getId()).orElseThrow().getProfileImageUrl())
                .isEqualTo("/uploads/before.png");
    }

    @Test
    @DisplayName("저장소가 멈추면 사진 주소는 503이고 오래 캐시되지 않는다")
    void 사진_주소는_503() throws Exception {
        mockMvc.perform(get("/uploads/x"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, Matchers.not(Matchers.containsString("immutable"))));
    }

    @Test
    @DisplayName("사진 본문을 읽다가 끊기면 503이고 오래 캐시되지 않는다")
    void 읽다가_끊기면_503() throws Exception {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new SocketTimeoutException("Read timed out");
            }
        };
        GetObjectResponse found = GetObjectResponse.builder().contentType("image/png").contentLength(100L).build();
        doReturn(new ResponseInputStream<>(found, broken)).when(fileStorageService).open("x");

        mockMvc.perform(get("/uploads/x"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, Matchers.not(Matchers.containsString("immutable"))));
    }
}
