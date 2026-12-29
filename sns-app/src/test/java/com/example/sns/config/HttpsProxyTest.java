package com.example.sns.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

import com.example.messages.auth.AuthCookies;
import com.example.sns.support.LoginAttemptKeys;
import com.example.sns.support.TestUsers;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.annotation.DirtiesContext;

/**
 * TLS를 끝내는 앞단 뒤에서의 동작. 앱은 모든 요청을 http로 알고, Host와 Origin은 브라우저가 본 값이 온다.
 * 리다이렉트의 Location과 출처 검사는 톰캣을 거쳐야 정해져서 실제로 띄우고, Host와 Origin을 마음대로 넣으려고 소켓으로 보낸다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "service.base-url=https://sns.example.com",
        "spring.datasource.url=jdbc:h2:mem:httpsproxy;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DirtiesContext
class HttpsProxyTest {

    private static final String HOST = "sns.example.com";
    private static final String ORIGIN = "https://" + HOST;

    @LocalServerPort
    private int port;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private StringRedisTemplate redis;

    @BeforeAll
    void 회원_만들기() {
        testUsers.create("secure");
    }

    @AfterEach
    void 비우기() {
        LoginAttemptKeys.clear(redis);
    }

    @Test
    @DisplayName("로그인과 로그아웃의 쿠키는 모두 Secure다")
    void 쿠키는_Secure() throws IOException {
        for (Response response : List.of(login(), send("POST", "/api/users/logout", HOST, "", "Origin: " + ORIGIN))) {
            assertThat(response.status()).isEqualTo(200);
            assertThat(response.headers("Set-Cookie")).hasSize(2)
                    .allSatisfy(cookie -> assertThat(cookie).contains("; Secure"));
        }
    }

    @Test
    @DisplayName("서비스 주소의 Origin은 WebSocket에 연결되고 다른 Origin은 403이다")
    void WebSocket_출처() throws IOException {
        String cookie = "Cookie: " + loginCookie();

        assertThat(handshake(HOST, ORIGIN, cookie)).isEqualTo(101);
        assertThat(handshake(HOST, "https://evil.example.com", cookie)).isEqualTo(403);
    }

    @Test
    @DisplayName("서비스 주소와 달라도 같은 출처인 WebSocket 연결은 된다(로컬에서 다른 포트로 바로 붙는 경우)")
    void WebSocket_같은_출처() throws IOException {
        String local = "localhost:" + port;

        assertThat(handshake(local, "http://" + local, "Cookie: " + loginCookie())).isEqualTo(101);
    }

    @Test
    @DisplayName("리다이렉트는 상대 경로로 보내 https 화면에서 http로 내려가지 않는다")
    void 리다이렉트는_상대_경로() throws IOException {
        Response post = send("GET", "/post", HOST, "");
        Response admin = send("GET", "/admin/reports", HOST, "");

        assertSoftly(softly -> {
            softly.assertThat(post.headers("Location")).containsExactly("/login");
            softly.assertThat(admin.headers("Location")).containsExactly("/");
        });
    }

    @Test
    @DisplayName("상대 경로 리다이렉트 설정이 운영 설정 파일에 있다")
    void 운영_설정() throws IOException {
        // 테스트의 application.properties가 운영 파일을 가려서, 위 테스트만으로는 운영 파일에서 빠진 것을 모른다
        Properties main = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("src/main/resources/application.properties"))) {
            main.load(reader);
        }

        assertThat(main.getProperty("server.tomcat.use-relative-redirects")).isEqualTo("true");
    }

    private Response login() throws IOException {
        return send("POST", "/api/users/login", HOST, "{\"username\":\"secure\",\"password\":\"Test1234!\"}",
                "Origin: " + ORIGIN, "Content-Type: application/json");
    }

    private String loginCookie() throws IOException {
        return login().headers("Set-Cookie").stream()
                .filter(cookie -> cookie.startsWith(AuthCookies.ACCESS + "="))
                .map(cookie -> cookie.substring(0, cookie.indexOf(';')))
                .findFirst().orElseThrow();
    }

    private int handshake(String host, String origin, String cookie) throws IOException {
        return send("GET", "/ws", host, "", "Origin: " + origin, cookie, "Upgrade: websocket",
                "Connection: Upgrade", "Sec-WebSocket-Version: 13",
                "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==").status();
    }

    /** 상태 줄과 헤더까지만 읽는다. 101 응답은 연결이 끊기지 않는다 */
    private Response send(String method, String path, String host, String body, String... headers)
            throws IOException {
        List<String> request = new ArrayList<>(List.of(method + " " + path + " HTTP/1.1", "Host: " + host,
                "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length));
        request.addAll(List.of(headers));
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write((String.join("\r\n", request) + "\r\n\r\n" + body)
                    .getBytes(StandardCharsets.UTF_8));
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            int status = Integer.parseInt(reader.readLine().split(" ")[1]);
            List<String> lines = new ArrayList<>();
            for (String line = reader.readLine(); line != null && !line.isEmpty(); line = reader.readLine()) {
                lines.add(line);
            }
            return new Response(status, lines);
        }
    }

    private record Response(int status, List<String> lines) {
        List<String> headers(String name) {
            String prefix = name.toLowerCase() + ":";
            return lines.stream().filter(line -> line.toLowerCase().startsWith(prefix))
                    .map(line -> line.substring(prefix.length()).trim())
                    .toList();
        }
    }
}
