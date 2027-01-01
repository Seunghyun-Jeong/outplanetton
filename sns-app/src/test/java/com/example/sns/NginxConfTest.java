package com.example.sns;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.STRING;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.Socket;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.output.OutputFrame;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.MountableFile;

/**
 * 저장소 루트의 nginx.conf와 정적 파일 서버의 frontend/nginx.conf를 그대로 올려 확인한다. 이미지는 docker-compose.yml과 같게 둔다.
 *
 * 본 앱(8080), DM 앱(8130), 정적 파일 서버(8140) 자리에는 받은 요청을 응답 헤더로 돌려주는 스텁을 둔다. 스텁 컨테이너에
 * host.docker.internal 이름을 붙여서 nginx.conf를 고치지 않고, 맥에서 떠 있을 수 있는 앱의 포트도 쓰지 않는다.
 * 요청은 소켓으로 직접 쓴다. HTTP 클라이언트는 Host 헤더를 못 바꾸고 경로를 다듬기도 한다.
 */
class NginxConfTest {

    private static final String IMAGE = "nginx:1.27-alpine";
    private static final String SERVICE_HOST = "localhost:8000";
    private static final String PHOTO_HOST = "img.localhost:8000";
    private static final String COOKIES = "JWT_TOKEN=access; REFRESH_TOKEN=refresh";

    private static final String STUB_CONF = """
            server {
                listen 8080;
                add_header X-App main always;
                add_header X-Uri $request_uri always;
                add_header X-Cookie $http_cookie always;
                add_header X-Seen-Request-Id $http_x_request_id always;
                location / { return 200; }
            }
            server {
                listen 8130;
                add_header X-App dm always;
                add_header X-Uri $request_uri always;
                add_header X-Cookie $http_cookie always;
                add_header X-Seen-Request-Id $http_x_request_id always;
                location / { return 200; }
            }
            server {
                listen 8140;
                add_header X-App front always;
                add_header X-Uri $request_uri always;
                add_header X-Cookie $http_cookie always;
                add_header X-Seen-Request-Id $http_x_request_id always;
                location / { return 200; }
            }
            """;

    private static final Network NETWORK = Network.newNetwork();
    private static final GenericContainer<?> APPS = new GenericContainer<>(IMAGE)
            .withNetwork(NETWORK)
            .withNetworkAliases("host.docker.internal")
            .withCopyToContainer(Transferable.of(STUB_CONF), "/etc/nginx/conf.d/default.conf")
            .withExposedPorts(8080, 8130, 8140)
            .waitingFor(Wait.forListeningPort());
    private static final GenericContainer<?> FRONT = new GenericContainer<>(IMAGE)
            .withNetwork(NETWORK)
            // 테스트의 작업 폴더는 sns-app이다
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("..", "nginx.conf")),
                    "/etc/nginx/conf.d/default.conf")
            .withExposedPorts(80)
            .waitingFor(Wait.forListeningPort());

    private static final String INDEX_HTML = "<!DOCTYPE html><title>index</title>";
    private static final String ASSET = "console.log('asset')";
    // frontend/dist는 빌드해야 생겨서 쓰지 않고 테스트용 파일을 넣는다
    private static final GenericContainer<?> STATIC = new GenericContainer<>("nginxinc/nginx-unprivileged:1.30.6-alpine")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("..", "frontend", "nginx.conf")),
                    "/etc/nginx/conf.d/default.conf")
            .withCopyToContainer(Transferable.of(INDEX_HTML), "/usr/share/nginx/html/index.html")
            .withCopyToContainer(Transferable.of(ASSET), "/usr/share/nginx/html/assets/index-abc.js")
            .withExposedPorts(8080)
            .waitingFor(Wait.forListeningPort());

    @BeforeAll
    static void start() {
        APPS.start();
        FRONT.start();
        STATIC.start();
    }

    @AfterAll
    static void stop() {
        STATIC.stop();
        FRONT.stop();
        APPS.stop();
        NETWORK.close();
    }

    @Test
    @DisplayName("사진 호스트의 GET, HEAD /uploads/는 쿠키 없이 본 앱으로 간다")
    void 사진은_쿠키_없이_본_앱으로() throws IOException {
        for (String method : List.of("GET", "HEAD")) {
            Response response = send(method, PHOTO_HOST, "/uploads/a.png");

            assertThat(response.status()).isEqualTo(200);
            assertThat(response.headers()).containsEntry("X-App", "main")
                    .containsEntry("X-Uri", "/uploads/a.png")
                    .doesNotContainKey("X-Cookie");
        }
    }

    @Test
    @DisplayName("사진 호스트에서는 페이지, API, WebSocket, 사진 읽기가 아닌 요청이 열리지 않는다")
    void 사진_호스트는_사진만() throws IOException {
        for (String path : List.of("/", "/api/posts", "/api/chats", "/ws", "/uploads/../api/posts",
                "/uploads/%2e%2e/api/chats")) {
            assertBlocked("GET", PHOTO_HOST, path);
        }
        for (String method : List.of("POST", "PUT", "DELETE")) {
            assertBlocked(method, PHOTO_HOST, "/uploads/a.png");
        }
    }

    @Test
    @DisplayName("서비스 호스트에서는 경로를 바꿔 써도 사진이 열리지 않는다")
    void 서비스_호스트는_사진을_막는다() throws IOException {
        // 등록하지 않은 Host로 들어와도 서비스 호스트의 규칙을 탄다
        for (String host : List.of(SERVICE_HOST, "127.0.0.1:8000")) {
            for (String path : List.of("/uploads/a.png", "/%75ploads/a.png", "//uploads/a.png",
                    "/uploads%2Fa.png", "/api/../uploads/a.png", "/api/chats/%2e%2e/%2e%2e/uploads/a.png")) {
                assertBlocked("GET", host, path);
            }
            assertBlocked("HEAD", host, "/uploads/a.png");
        }
    }

    @Test
    @DisplayName("서비스 호스트의 다른 요청은 본 앱으로, /api/chats는 액세스 쿠키만 받아 DM 앱으로 간다")
    void 서비스_호스트의_경로_나누기() throws IOException {
        assertThat(send("GET", SERVICE_HOST, "/").headers())
                .containsEntry("X-App", "main").containsEntry("X-Cookie", COOKIES);
        for (String path : List.of("/api/chats", "/api/chats/3")) {
            assertThat(send("GET", SERVICE_HOST, path).headers()).as(path)
                    .containsEntry("X-App", "dm").containsEntry("X-Cookie", "JWT_TOKEN=access");
        }
    }

    @Test
    @DisplayName("React 화면(/login, /signup, /password, /chat)과 /assets/는 쿠키 없이 정적 파일 서버로 간다")
    void 정적_파일은_쿠키_없이() throws IOException {
        for (String path : List.of("/login", "/signup", "/password", "/login?notice=a", "/password?x=1",
                "/chat", "/chat/", "/chat/3", "/chat/abc", "/chat?x=1", "/assets/index-abc.js")) {
            assertThat(send("GET", SERVICE_HOST, path).headers()).as(path)
                    .containsEntry("X-App", "front")
                    .containsEntry("X-Uri", path)
                    .doesNotContainKey("X-Cookie");
        }
    }

    @Test
    @DisplayName("React 화면 주소와 앞부분만 같은 주소는 본 앱으로 간다")
    void 비슷한_주소는_본_앱으로() throws IOException {
        for (String path : List.of("/login/x", "/login/", "/signupx", "/passwordx", "/password/", "/assets",
                "/chatx", "/chats", "/api/users/login", "/api/users/password")) {
            assertThat(send("GET", SERVICE_HOST, path).headers()).as(path).containsEntry("X-App", "main");
        }
    }

    @Test
    @DisplayName("앱으로 넘기는 모든 location은 브라우저가 보낸 X-Request-Id를 덮어쓴다")
    void 요청_ID를_덮어쓴다() throws IOException {
        for (Response response : List.of(send("GET", PHOTO_HOST, "/uploads/a.png"),
                send("GET", SERVICE_HOST, "/api/chats"), send("GET", SERVICE_HOST, "/"),
                send("GET", SERVICE_HOST, "/login"))) {
            assertThat(response.headers().get("X-Seen-Request-Id")).matches("[0-9a-f]{32}");
        }
    }

    @Test
    @DisplayName("접속 로그는 요청마다 한 줄이고 요청 ID가 있으며 쿼리 문자열이 남지 않는다")
    void 접속_로그() throws IOException {
        for (String host : List.of(SERVICE_HOST, PHOTO_HOST)) {
            String path = "/uploads/log-" + host.hashCode();
            String id = send("GET", host, path + "?q=secret-query").headers().get("X-Seen-Request-Id");

            // 로그는 응답보다 늦게 도착할 수 있다
            await().untilAsserted(() -> assertThat(FRONT.getLogs(OutputFrame.OutputType.STDOUT).lines()
                    .filter(line -> line.contains(path)))
                    .singleElement(as(STRING))
                    // 서비스 호스트는 /uploads/를 앱에 넘기지 않아 ID를 되돌려받지 못한다
                    .containsPattern(" " + (id != null ? id : "[0-9a-f]{32}") + " ")
                    .contains("GET \"" + path + "\" ")
                    .doesNotContain("secret-"));
        }
    }

    @Test
    @DisplayName("정적 파일 서버의 HTML은 저장하지 않게 하고 다른 사이트의 iframe에 넣지 못하게 한다")
    void HTML_응답_헤더() throws IOException {
        for (String path : List.of("/login", "/signup", "/chat", "/chat/3")) {
            Response response = sendStatic(path);

            assertThat(response.status()).as(path).isEqualTo(200);
            assertThat(response.body()).as(path).isEqualTo(INDEX_HTML);
            assertThat(response.headers()).as(path)
                    .containsEntry("Cache-Control", "no-store")
                    .containsEntry("X-Frame-Options", "DENY")
                    .containsEntry("X-Content-Type-Options", "nosniff");
        }
    }

    @Test
    @DisplayName("/assets/의 파일은 1년 immutable 캐시다")
    void 해시가_붙은_파일은_오래_캐시한다() throws IOException {
        Response response = sendStatic("/assets/index-abc.js");

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(ASSET);
        assertThat(response.headers())
                .containsEntry("Cache-Control", "public, max-age=31536000, immutable")
                .containsEntry("X-Content-Type-Options", "nosniff");
    }

    @Test
    @DisplayName("없는 /assets/ 파일은 index.html이 아니라 404고 캐시하게 하지 않는다")
    void 없는_파일은_404() throws IOException {
        Response response = sendStatic("/assets/none.js");

        assertThat(response.status()).isEqualTo(404);
        assertThat(response.body()).isNotEqualTo(INDEX_HTML);
        assertThat(response.headers()).doesNotContainKey("Cache-Control")
                .containsEntry("X-Content-Type-Options", "nosniff");
    }

    @Test
    @DisplayName("정적 파일 서버의 probe 경로는 200이다")
    void probe_경로() throws IOException {
        assertThat(sendStatic("/healthz").status()).isEqualTo(200);
    }

    /** 앱에 넘기지 않고 앞단에서 404로 끝나야 한다 */
    private void assertBlocked(String method, String host, String path) throws IOException {
        Response response = send(method, host, path);

        assertThat(response.status()).as("%s %s%s", method, host, path).isEqualTo(404);
        assertThat(response.headers()).as("%s %s%s", method, host, path).doesNotContainKey("X-App");
    }

    private Response send(String method, String host, String path) throws IOException {
        return send(FRONT, 80, method, host, path);
    }

    private Response sendStatic(String path) throws IOException {
        return send(STATIC, 8080, "GET", SERVICE_HOST, path);
    }

    private Response send(GenericContainer<?> server, int port, String method, String host, String path)
            throws IOException {
        try (Socket socket = new Socket(server.getHost(), server.getMappedPort(port))) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write((method + " " + path + " HTTP/1.1\r\n"
                    + "Host: " + host + "\r\n"
                    + "Cookie: " + COOKIES + "\r\n"
                    + "X-Request-Id: from-browser\r\n"
                    + "Referer: http://localhost:8000/?q=secret-referer\r\n"
                    + "Content-Length: 0\r\n"
                    + "Connection: close\r\n\r\n").getBytes(UTF_8));
            String[] message = new String(socket.getInputStream().readAllBytes(), UTF_8).split("\r\n\r\n", 2);
            String[] head = message[0].split("\r\n");
            Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (int i = 1; i < head.length; i++) {
                String[] header = head[i].split(": ", 2);
                headers.put(header[0], header[1]);
            }
            return new Response(Integer.parseInt(head[0].split(" ")[1]), headers, message[1]);
        }
    }

    private record Response(int status, Map<String, String> headers, String body) {
    }
}
