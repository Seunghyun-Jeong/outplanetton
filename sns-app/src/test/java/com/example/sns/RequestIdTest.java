package com.example.sns;

import static com.example.messages.logging.LogCapture.requestId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.messages.logging.LogCapture;
import com.example.sns.client.NotificationClient;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.event.OutboxRelay;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 요청 ID가 실제 Tomcat의 응답, 로그, Outbox, Kafka 메시지까지 이어지는지, 로그에 비밀번호와 토큰이 남지 않는지 확인한다.
 * 요청이 커밋한 데이터를 쓰므로 DB를 따로 쓰고 끝나면 버린다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:requestid;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1")
@DirtiesContext
class RequestIdTest {

    private static final String ID = "0123456789abcdef0123456789abcdef";

    @LocalServerPort
    private int port;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private NotificationClient notificationClient;

    @SuppressWarnings("rawtypes")
    @MockitoBean
    private KafkaTemplate kafkaTemplate;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    @DisplayName("로그인하지 않아 거절하는 401 응답에도 요청 ID가 있다")
    void 거절_응답에도_ID가_있다() throws Exception {
        HttpResponse<String> response = send(request("/api/notifications").header("X-Request-Id", ID));

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("X-Request-Id")).contains(ID);
    }

    @Test
    @DisplayName("처리하지 않은 예외의 500 로그에 요청 ID가 있다")
    void 처리하지_않은_예외_로그에도_ID가_있다() throws Exception {
        User user = testUsers.create("boom");
        when(notificationClient.recent(user.getId())).thenThrow(new IllegalStateException("터짐"));

        try (LogCapture logs = LogCapture.capture()) {
            HttpResponse<String> response = send(as(user, request("/api/notifications")).header("X-Request-Id", ID));

            assertThat(response.statusCode()).isEqualTo(500);
            assertThat(response.headers().firstValue("X-Request-Id")).contains(ID);
            await().untilAsserted(() -> assertThat(logs.containing("Servlet.service()"))
                    .singleElement()
                    .satisfies(event -> assertThat(requestId(event)).isEqualTo(ID)));
        }
    }

    @Test
    @DisplayName("좋아요 요청의 ID가 Outbox 행과 Kafka 메시지 헤더에 같은 값으로 들어간다")
    @SuppressWarnings("unchecked")
    void 좋아요의_ID가_Kafka까지_간다() throws Exception {
        Post post = testPosts.create(testUsers.create("author"));
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        HttpResponse<String> response = send(as(testUsers.create("liker"),
                request("/api/posts/" + post.getId() + "/like"))
                .header("X-Request-Id", ID)
                .PUT(HttpRequest.BodyPublishers.noBody()));
        relay.relayPending();

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(jdbcTemplate.queryForList("select request_id from notification_outbox", String.class))
                .containsExactly(ID);
        ArgumentCaptor<ProducerRecord<String, String>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(sent.capture());
        assertThat(sent.getValue().headers().lastHeader("X-Request-Id").value())
                .asString(StandardCharsets.UTF_8).isEqualTo(ID);
    }

    @Test
    @DisplayName("로그인 성공과 실패의 로그에 비밀번호와 발급한 토큰이 없다")
    void 로그에_비밀번호와_토큰이_없다() throws Exception {
        testUsers.create("secretive");

        try (LogCapture logs = LogCapture.capture()) {
            HttpResponse<String> failed = login("secretive", "Wrong9876!");
            HttpResponse<String> succeeded = login("secretive", "Test1234!");

            assertThat(failed.statusCode()).isEqualTo(401);
            assertThat(succeeded.statusCode()).isEqualTo(200);
            List<String> tokens = succeeded.headers().allValues("Set-Cookie").stream()
                    .map(cookie -> cookie.substring(cookie.indexOf('=') + 1, cookie.indexOf(';')))
                    .toList();
            assertThat(tokens).hasSize(2);
            for (String secret : List.of("Wrong9876!", "Test1234!", tokens.get(0), tokens.get(1))) {
                assertThat(logs.containing(secret)).isEmpty();
            }
        }
    }

    @Test
    @DisplayName("로그인 이력에 요청 ID가 남는다")
    void 로그인_이력에도_ID가_있다() throws Exception {
        testUsers.create("tracked");

        send(loginRequest("tracked", "Test1234!").header("X-Request-Id", ID));

        assertThat(jdbcTemplate.queryForList("select request_id from login_history where user_id = "
                + "(select id from user where username = 'tracked')", String.class))
                .containsExactly(ID);
    }

    private HttpResponse<String> login(String username, String password) throws Exception {
        return send(loginRequest(username, password));
    }

    private HttpRequest.Builder loginRequest(String username, String password) {
        return request("/api/users/login")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"));
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
    }

    private HttpRequest.Builder as(User user, HttpRequest.Builder request) {
        Cookie cookie = testUsers.cookie(user);
        return request.header("Cookie", cookie.getName() + "=" + cookie.getValue());
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
