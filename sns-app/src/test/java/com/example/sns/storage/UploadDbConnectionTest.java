package com.example.sns.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sns.entity.User;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.FileStorageService;
import com.example.sns.support.TestUsers;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 저장소에 올리는 동안 DB 커넥션을 점유하지 않는지. 점유하면 저장소가 느려질 때 커넥션 풀이 말라 사진과 무관한 요청까지 멈춘다.
 * 요청 전체(인증 필터, OSIV 포함)를 태워야 해서 테스트에 @Transactional을 붙이지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
class UploadDbConnectionTest {

    @Autowired MockMvc mockMvc;
    @Autowired TestUsers testUsers;
    @Autowired UserRepository userRepository;
    @Autowired DataSource dataSource;
    @MockitoSpyBean FileStorageService fileStorageService;

    private final List<Integer> activeConnections = new ArrayList<>();
    private User user;

    @BeforeEach
    void setUp() throws SQLException {
        user = testUsers.create("dbconn");
        HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
        Answer<String> countConnections = invocation -> {
            activeConnections.add(hikari.getHikariPoolMXBean().getActiveConnections());
            return "/uploads/stub";
        };
        doAnswer(countConnections).when(fileStorageService).storePostImage(any(), any());
        doAnswer(countConnections).when(fileStorageService).storeProfileImage(any(), any());
    }

    @AfterEach
    void cleanUp() {
        userRepository.deleteById(user.getId());
    }

    @Test
    @DisplayName("글 사진을 올리는 동안 DB 커넥션을 점유하지 않는다")
    void 글_사진() throws Exception {
        mockMvc.perform(multipart("/api/posts")
                        .file(new MockMultipartFile("image", "a.png", "image/png", new byte[]{1}))
                        .param("content", "사진 글")
                        .cookie(testUsers.cookie(user)))
                .andExpect(status().isOk());

        assertThat(activeConnections).containsExactly(0);
    }

    @Test
    @DisplayName("프로필 사진을 올리는 동안 DB 커넥션을 점유하지 않는다")
    void 프로필_사진() throws Exception {
        mockMvc.perform(multipart("/api/users/profile-image")
                        .file(new MockMultipartFile("profileImage", "a.png", "image/png", new byte[]{1}))
                        .cookie(testUsers.cookie(user)))
                .andExpect(status().isOk());

        assertThat(activeConnections).containsExactly(0);
        assertThat(userRepository.findById(user.getId()).orElseThrow().getProfileImageUrl()).isEqualTo("/uploads/stub");
    }
}
