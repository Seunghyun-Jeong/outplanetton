package com.example.sns.support;

import static org.awaitility.Awaitility.await;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 다른 앱의 bootJar를 운영 설정 그대로 별도 프로세스로 띄운다. 분리 통합 테스트가 쓴다.
 *
 * 빈 폴더에서 띄운다. 저장소의 secrets.properties(실제 계정)를 읽지 않게 하려는 것이다.
 * 다시 띄우면 같은 포트를 쓰고 로그를 이어 적는다.
 */
public class AppProcess {

    private static final Duration START_TIMEOUT = Duration.ofSeconds(90);

    private final String jarProperty;
    private final int port = freePort();
    private final int managementPort = freePort();
    private final HttpClient http = HttpClient.newHttpClient();
    private Path directory;
    private Process process;

    /** @param jarProperty jar 경로가 든 시스템 속성 이름(build.gradle의 test 작업) */
    public AppProcess(String jarProperty) {
        this.jarProperty = jarProperty;
    }

    public String url() {
        return "http://127.0.0.1:" + port;
    }

    /** 앱이 운영 설정의 상대 경로로 파일 로그를 남기는 곳 */
    public Path logFile(String applicationName) {
        return directory.resolve("logs").resolve(applicationName + "-" + port + ".json");
    }

    /** 띄우고 health가 UP이 될 때까지 기다린다 */
    public void start(Map<String, String> environment) throws IOException {
        if (directory == null) {
            directory = Files.createTempDirectory("app-process");
        }
        File log = directory.resolve("app.log").toFile();
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder builder = new ProcessBuilder(java, "-jar", System.getProperty(jarProperty))
                .directory(directory.toFile())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log));
        builder.environment().putAll(environment);
        builder.environment().put("SERVER_PORT", String.valueOf(port));
        builder.environment().put("MANAGEMENT_PORT", String.valueOf(managementPort));
        process = builder.start();

        HttpRequest health = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + managementPort + "/actuator/health")).build();
        await().atMost(START_TIMEOUT).pollInterval(Duration.ofMillis(500)).ignoreExceptionsInstanceOf(IOException.class)
                .failFast(() -> {
                    if (!process.isAlive()) {
                        throw new IllegalStateException(jarProperty + " 앱이 죽었다:\n" + Files.readString(log.toPath()));
                    }
                })
                .until(() -> http.send(health, HttpResponse.BodyHandlers.discarding()).statusCode() == 200);
    }

    public void stop() throws InterruptedException {
        process.destroy();
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor();
        }
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
