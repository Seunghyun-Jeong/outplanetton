package com.example.sns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.BindMode;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

/** logging/nginx/rotate-logs.sh를 docker-compose.yml처럼 nginx 컨테이너에 올려 확인한다. 이미지도 같게 둔다 */
class NginxLogRotateTest {

    private static final Path SCRIPT = Path.of("..", "logging", "nginx", "rotate-logs.sh");

    @TempDir
    Path logs;

    @Test
    @DisplayName("nginx 컨테이너가 시작할 때 로그를 날짜 붙은 파일로 옮기고 14일 지난 것은 지운다")
    void 시작할_때_회전() throws IOException {
        // 실행 권한이 없으면 nginx 이미지가 건너뛴다
        assertThat(Files.isExecutable(SCRIPT)).isTrue();
        Files.writeString(logs.resolve("access.log"), "before-start\n");
        Files.createFile(logs.resolve("error.log"));
        write("access.log-old", Duration.ofDays(15));
        write("error.log-recent", Duration.ofDays(13));
        String today = LocalDate.now(ZoneOffset.UTC).format(DateTimeFormatter.BASIC_ISO_DATE);

        try (GenericContainer<?> nginx = new GenericContainer<>("nginx:1.27-alpine")
                .withCopyFileToContainer(MountableFile.forHostPath(SCRIPT, 0755),
                        "/docker-entrypoint.d/40-rotate-logs.sh")
                .withFileSystemBind(logs.toString(), "/var/log/nginx", BindMode.READ_WRITE)
                .withExposedPorts(80)
                .waitingFor(Wait.forListeningPort())) {
            nginx.start();

            assertThat(logs.resolve("access.log-" + today)).hasContent("before-start\n");
            // 빈 파일은 옮기지 않는다
            assertThat(names()).doesNotContain("error.log-" + today, "access.log-old").contains("error.log-recent");

            // 같은 날 다시 시작하면 먼저 옮긴 파일을 덮어쓰지 않는다
            Files.writeString(logs.resolve("access.log"), "after-start\n");
            nginx.getDockerClient().restartContainerCmd(nginx.getContainerId()).exec();
            // 엔트리포인트 스크립트가 모두 끝나면 이미지가 남기는 줄이다. 시작할 때마다 한 번씩 찍힌다
            await().untilAsserted(() -> assertThat(nginx.getLogs()).containsPattern(
                    "(?s)Configuration complete.*Configuration complete"));

            assertThat(logs.resolve("access.log-" + today)).hasContent("before-start\n");
            assertThat(logs.resolve("access.log")).content().startsWith("after-start\n");
        }
    }

    private void write(String name, Duration age) throws IOException {
        Path file = Files.writeString(logs.resolve(name), name + "\n");
        Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(age)));
    }

    private List<String> names() throws IOException {
        try (Stream<Path> files = Files.list(logs)) {
            return files.map(file -> file.getFileName().toString()).toList();
        }
    }
}
