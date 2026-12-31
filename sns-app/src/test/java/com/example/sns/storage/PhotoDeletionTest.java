package com.example.sns.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.example.messages.web.PhotoUrls;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.OutboxRepository;
import com.example.sns.repository.PhotoDeletionRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.PhotoDeletionService;
import com.example.sns.service.PostService;
import com.example.sns.service.UserService;
import com.example.sns.support.S3TestContainer;
import com.example.sns.support.TestImages;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import com.example.sns.support.TestWithdrawals;
import jakarta.persistence.EntityManagerFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/** 커밋과 롤백에 따른 결과를 봐야 해서 테스트에 트랜잭션을 걸지 않는다. 저장소가 멈춘 요청은 StorageDownTest가 본다 */
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=WARN"
})
@ContextConfiguration(initializers = S3TestContainer.class)
class PhotoDeletionTest {

    @Autowired PostService postService;
    @Autowired UserService userService;
    @Autowired PhotoDeletionService photoDeletionService;
    @Autowired PhotoDeletionRepository photoDeletionRepository;
    @Autowired PostRepository postRepository;
    @Autowired UserRepository userRepository;
    @Autowired OutboxRepository outboxRepository;
    @Autowired TestUsers testUsers;
    @Autowired TestWithdrawals testWithdrawals;
    @Autowired TestPosts testPosts;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired EntityManagerFactory entityManagerFactory;
    @MockitoSpyBean S3Client s3;

    private final List<User> users = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        users.forEach(user -> userRepository.deleteById(user.getId()));
        photoDeletionRepository.deleteAll();
        outboxRepository.deleteAll();
    }

    @Test
    @DisplayName("글을 지우면 그 사진의 _1600, _640만 지워지고 다른 글의 사진은 남는다")
    void 글_삭제() {
        User user = user("delpost");
        Post deleted = upload(user);
        Post kept = upload(user);
        assertThat(files(deleted)).hasSize(2).allMatch(this::exists);

        delete(deleted, user);
        photoDeletionService.deletePending();

        assertThat(files(deleted)).noneMatch(this::exists);
        assertThat(files(kept)).allMatch(this::exists);
        assertThat(photoDeletionRepository.count()).isZero();
    }

    @Test
    @DisplayName("움직이는 GIF 글을 지우면 _1600, _640, _gif가 모두 지워진다")
    void GIF_글_삭제() {
        User user = user("delgif");
        Post post = upload(user, "image/gif", TestImages.animatedGif());
        assertThat(files(post)).hasSize(3).allMatch(this::exists);

        delete(post, user);
        photoDeletionService.deletePending();

        assertThat(files(post)).noneMatch(this::exists);
    }

    @Test
    @DisplayName("_1600이 없는 옛 사진은 그 파일이 지워진다")
    void 옛_사진_삭제() {
        User user = user("delold");
        put("/uploads/post_1_123.png");
        Post post = post(user, "/uploads/post_1_123.png");

        delete(post, user);
        photoDeletionService.deletePending();

        assertThat(exists("/uploads/post_1_123.png")).isFalse();
    }

    @Test
    @DisplayName("탈퇴하면 그 회원의 모든 글 사진과 프로필 사진만 지워진다")
    void 탈퇴() {
        User leaver = user("leaver");
        User stayer = user("stayer");
        List<String> gone = new ArrayList<>(files(upload(leaver)));
        gone.addAll(files(upload(leaver)));
        gone.add(changeProfile(leaver));
        List<String> kept = new ArrayList<>(files(upload(stayer)));
        kept.add(changeProfile(stayer));
        assertThat(gone).allMatch(this::exists);

        testWithdrawals.withdrawAndPurge(leaver);
        photoDeletionService.deletePending();

        assertThat(gone).noneMatch(this::exists);
        assertThat(kept).allMatch(this::exists);
        assertThat(photoDeletionRepository.count()).isZero();
    }

    @Test
    @DisplayName("프로필 사진을 바꾸면 옛 파일은 지워지고 새 파일은 남는다")
    void 프로필_사진_변경() {
        User user = user("newface");
        String before = changeProfile(user);
        String after = changeProfile(user);

        photoDeletionService.deletePending();

        assertThat(exists(before)).isFalse();
        assertThat(exists(after)).isTrue();
    }

    @Test
    @DisplayName("글 삭제가 롤백되면 사진이 남는다")
    void 글_삭제_롤백() {
        User user = user("rollpost");
        Post post = upload(user);

        transactionTemplate.executeWithoutResult(status -> {
            delete(post, user);
            status.setRollbackOnly();
        });
        photoDeletionService.deletePending();

        assertThat(postRepository.existsById(post.getId())).isTrue();
        assertThat(files(post)).allMatch(this::exists);
    }

    @Test
    @DisplayName("탈퇴가 롤백되면 글 사진과 프로필 사진이 남는다")
    void 탈퇴_롤백() {
        User user = user("rolluser");
        List<String> files = new ArrayList<>(files(upload(user)));
        files.add(changeProfile(user));

        testWithdrawals.requestExpired(user);

        transactionTemplate.executeWithoutResult(status -> {
            testWithdrawals.purge(user);
            status.setRollbackOnly();
        });
        photoDeletionService.deletePending();

        assertThat(userRepository.existsById(user.getId())).isTrue();
        assertThat(files).allMatch(this::exists);
    }

    @Test
    @DisplayName("저장소 오류로 지우지 못한 사진은 다음 실행에서 지워진다")
    void 다음_실행에서_재시도() {
        User user = user("retry");
        Post post = upload(user);
        delete(post, user);
        doThrow(SdkClientException.create("down")).when(s3).deleteObject(any(Consumer.class));

        photoDeletionService.deletePending();

        assertThat(photoDeletionRepository.count()).isEqualTo(1);
        assertThat(files(post)).allMatch(this::exists);

        reset(s3);
        photoDeletionService.deletePending();

        assertThat(photoDeletionRepository.count()).isZero();
        assertThat(files(post)).noneMatch(this::exists);
    }

    @Test
    @DisplayName("한 행이 실패해도 다음 배치의 행까지 지워진다")
    void 실패한_행만_남는다() {
        transactionTemplate.executeWithoutResult(status -> {
            for (int i = 0; i <= 100; i++) {
                photoDeletionService.schedule("/uploads/none_" + i);
            }
        });
        doThrow(SdkClientException.create("broken")).doCallRealMethod().when(s3).deleteObject(any(Consumer.class));

        photoDeletionService.deletePending();

        assertThat(photoDeletionRepository.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("탈퇴하는 회원의 글이 늘어도 조회 쿼리 수가 같다")
    void 탈퇴_쿼리_수() {
        // cascade의 지연 로딩은 글마다 늘어서, 직접 작성한 쿼리(JPQL, 파생 쿼리)의 실행 수만 센다
        long few = countWithdrawalQueries("few", 1);
        long many = countWithdrawalQueries("many", 5);

        assertThat(many).as("글 1개일 때 %d회, 5개일 때 %d회", few, many).isEqualTo(few);
    }

    private long countWithdrawalQueries(String username, int posts) {
        User user = user(username);
        for (int i = 0; i < posts; i++) {
            testPosts.create(user);
        }
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        testWithdrawals.requestExpired(user);
        statistics.clear();
        testWithdrawals.purge(user);
        return statistics.getQueryExecutionCount();
    }

    private User user(String username) {
        User user = testUsers.create(username);
        users.add(user);
        return user;
    }

    private Post upload(User user) {
        return upload(user, "image/png", TestImages.PNG);
    }

    private Post upload(User user, String contentType, byte[] bytes) {
        Long id = postService.createPost("사진 글",
                new MockMultipartFile("image", "a", contentType, bytes), user.getId()).getId();
        return postRepository.findById(id).orElseThrow();
    }

    private Post post(User author, String imageUrl) {
        Post post = testPosts.create(author);
        post.setImageUrl(imageUrl);
        return postRepository.save(post);
    }

    private void delete(Post post, User user) {
        postService.deletePost(post.getId(), user.getUsername(), user.getRole().name());
    }

    private String changeProfile(User user) {
        userService.updateProfileImage(user.getId(),
                new MockMultipartFile("profileImage", "a.png", "image/png", TestImages.PNG));
        return userRepository.findById(user.getId()).orElseThrow().getProfileImageUrl();
    }

    private static List<String> files(Post post) {
        return PhotoUrls.files(post.getImageUrl());
    }

    private void put(String url) {
        s3.putObject(r -> r.bucket("sns-uploads").key(key(url)), RequestBody.fromBytes(TestImages.PNG));
    }

    private boolean exists(String url) {
        try {
            s3.headObject(r -> r.bucket("sns-uploads").key(key(url)));
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        }
    }

    private static String key(String url) {
        return url.substring("/uploads/".length());
    }
}
