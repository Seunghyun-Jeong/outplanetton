package com.example.sns.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.entity.UserBlock;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserBlockRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.support.S3TestContainer;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ContextConfiguration;

/** 없는 페이지를 홈으로 보내는 동작. MockMvc는 /error 디스패치를 하지 않아 실제로 띄운다 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = S3TestContainer.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NotFoundRedirectTest {

    // 브라우저가 주소창으로 페이지를 열 때 보내는 값
    private static final String PAGE = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";
    private static final String HOME_WITH_NOTICE = "/?notice=not-found";

    @LocalServerPort
    private int port;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private UserBlockRepository userBlockRepository;

    private final HttpClient http = HttpClient.newHttpClient();

    private User blocker;
    private User blocked;
    private Post post;
    private UserBlock block;

    @BeforeAll
    void 데이터_만들기() {
        blocker = testUsers.create("nfblocker");
        blocked = testUsers.create("nfblocked");
        post = testPosts.create(blocker);
        UserBlock userBlock = new UserBlock();
        userBlock.setBlocker(blocker);
        userBlock.setBlocked(blocked);
        block = userBlockRepository.save(userBlock);
    }

    @AfterAll
    void 데이터_지우기() {
        userBlockRepository.delete(block);
        postRepository.delete(post);
        userRepository.deleteAll(List.of(blocker, blocked));
    }

    @Test
    @DisplayName("없는 회원의 프로필과 없는 주소를 페이지로 열면 홈으로 보낸다")
    void 페이지의_404는_홈으로() throws Exception {
        SoftAssertions softly = new SoftAssertions();
        for (User viewer : new User[] {null, blocked}) {
            for (String path : List.of("/profile/999999", "/no-such-page", "/no/such/page?a=1")) {
                HttpResponse<Void> response = get(viewer, path, PAGE);

                softly.assertThat(response.statusCode()).as(path).isEqualTo(302);
                softly.assertThat(response.headers().allValues("Location")).as(path)
                        .containsExactly(HOME_WITH_NOTICE);
            }
        }
        softly.assertAll();
    }

    @Test
    @DisplayName("API, HTML 조각, 스크립트, CSS, 사진의 404는 그대로 404다")
    void 페이지가_아닌_404는_그대로() throws Exception {
        List<String[]> requests = List.of(
                new String[] {"/api/no-such-api", PAGE},
                new String[] {"/posts/999999/modal", "*/*"},
                new String[] {"/posts/999999/comments", "*/*"},
                new String[] {"/posts/999999/comments/1", "*/*"},
                new String[] {"/posts/999999/comments/1/replies", "*/*"},
                new String[] {"/js/no-such.js", "*/*"},
                new String[] {"/css/no-such.css", "text/css,*/*;q=0.1"},
                new String[] {"/images/no-such.png", "image/avif,image/webp,*/*;q=0.8"},
                new String[] {"/uploads/no-such.png", "image/avif,image/webp,*/*;q=0.8"});

        SoftAssertions softly = new SoftAssertions();
        for (String[] request : requests) {
            HttpResponse<Void> response = get(blocked, request[0], request[1]);

            softly.assertThat(response.statusCode()).as(request[0]).isEqualTo(404);
            softly.assertThat(response.headers().firstValue("Location")).as(request[0]).isEmpty();
        }
        softly.assertAll();
    }

    @Test
    @DisplayName("차단 관계라 못 보는 글과 없는 글은 페이지로 열어도 응답이 같다")
    void 차단과_없는_대상은_같은_응답() throws Exception {
        HttpResponse<Void> hidden = get(blocked, "/posts/" + post.getId() + "/modal", PAGE);
        HttpResponse<Void> missing = get(blocked, "/posts/999999/modal", PAGE);

        assertSoftly(softly -> {
            softly.assertThat(hidden.statusCode()).isEqualTo(missing.statusCode()).isEqualTo(302);
            softly.assertThat(hidden.headers().allValues("Location"))
                    .isEqualTo(missing.headers().allValues("Location"))
                    .containsExactly(HOME_WITH_NOTICE);
        });
    }

    @Test
    @DisplayName("400은 홈으로 보내지 않는다")
    void 다른_오류는_그대로() throws Exception {
        for (String path : List.of("/profile/abc", "/feed?position=-1")) {
            HttpResponse<Void> response = get(null, path, PAGE);

            assertSoftly(softly -> {
                softly.assertThat(response.statusCode()).as(path).isEqualTo(400);
                softly.assertThat(response.headers().firstValue("Location")).as(path).isEmpty();
            });
        }
    }

    // 500과 홈의 404는 실제 요청으로 만들 수 없어 직접 부른다
    @Test
    @DisplayName("500과 홈의 404는 홈으로 보내지 않는다")
    void 서버_오류와_홈은_그대로() {
        NotFoundPageRedirect redirect = new NotFoundPageRedirect();

        assertThat(redirect.resolveErrorView(errorOf("/profile/1"), HttpStatus.INTERNAL_SERVER_ERROR, Map.of()))
                .isNull();
        assertThat(redirect.resolveErrorView(errorOf("/"), HttpStatus.NOT_FOUND, Map.of())).isNull();
    }

    private MockHttpServletRequest errorOf(String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, uri);
        return request;
    }

    private HttpResponse<Void> get(User viewer, String path, String accept) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Accept", accept);
        if (viewer != null) {
            Cookie cookie = testUsers.cookie(viewer);
            request.header("Cookie", cookie.getName() + "=" + cookie.getValue());
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.discarding());
    }
}
