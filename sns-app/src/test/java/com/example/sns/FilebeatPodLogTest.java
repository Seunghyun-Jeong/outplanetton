package com.example.sns;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.output.OutputFrame;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.MountableFile;

/**
 * logging/filebeat/filebeat.yml을 그대로 올려 쿠버네티스의 /var/log/pods를 읽는 입력을 확인한다. 이미지는
 * docker-compose.yml과 같게 둔다. 출력만 명령줄에서 콘솔로 바꾼다.
 */
class FilebeatPodLogTest {

    private static final String IMAGE = "docker.elastic.co/beats/filebeat:9.5.9";
    private static final String APP = "/var/log/pods/sns_sns-app-7d9f8b6c5-abcde_1111/app/";
    private static final String GATEWAY = "/var/log/pods/sns_sns-nginx-5c6d7e8f9-fghij_2222/nginx/";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    @DisplayName("파드 로그는 CRI 접두사를 떼고 나뉜 줄을 이어 읽고, 회전해 압축한 파일도 한 번만 읽는다")
    void 파드_로그_읽기() throws Exception {
        try (GenericContainer<?> filebeat = new GenericContainer<>(IMAGE)
                .withCreateContainerCmdModifier(command -> command.withUser("root"))
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("..", "logging", "filebeat",
                        "filebeat.yml")), "/usr/share/filebeat/filebeat.yml")
                .withCopyToContainer(Transferable.of(cri("stdout", "F", "app-first")
                        + cri("stdout", "P", "app-split-") + cri("stdout", "P", "over-three-")
                        + cri("stdout", "F", "lines") + cri("stderr", "F", "app-stderr")), APP + "0.log")
                .withCopyToContainer(Transferable.of(cri("stdout", "F", "app-rotated")),
                        APP + "0.log.20261228-000000")
                .withCopyToContainer(Transferable.of(gzip(cri("stdout", "F", "app-compressed"))),
                        APP + "0.log.20261227-000000.gz")
                // kubelet이 압축하는 동안 만드는 파일
                .withCopyToContainer(Transferable.of(cri("stdout", "F", "ignored-tmp")),
                        APP + "0.log.20261226-000000.tmp")
                .withCopyToContainer(Transferable.of(cri("stdout", "F", "notification-line")),
                        "/var/log/pods/sns_notification-app-6b7c8d9f4-klmno_3333/app/0.log")
                .withCopyToContainer(Transferable.of(cri("stdout", "F", "dm-line")),
                        "/var/log/pods/sns_dm-app-8f9a0b1c2-pqrst_4444/app/1.log")
                .withCopyToContainer(Transferable.of(cri("stdout", "F", "gateway-line")), GATEWAY + "0.log")
                .withCopyToContainer(Transferable.of(cri("stdout", "F", "ignored-namespace")),
                        "/var/log/pods/kube-system_coredns-1234_5555/coredns/0.log")
                .withCopyToContainer(Transferable.of(cri("stdout", "F", "ignored-controller")),
                        "/var/log/pods/nginx-gateway_nginx-gateway-1234_6666/nginx-gateway/0.log")
                .withCommand("filebeat", "-e", "--strict.perms=false", "-E", "output.logstash.enabled=false",
                        "-E", "output.console.enabled=true")) {
            filebeat.start();

            await().atMost(Duration.ofMinutes(1)).untilAsserted(() -> assertThat(events(filebeat)).hasSize(8));
            // 이미 읽은 회전 파일을 kubelet처럼 압축한다. 다음 검색(10초 간격)에서 다시 읽으면 안 된다
            assertThat(filebeat.execInContainer("gzip", APP + "0.log.20261228-000000").getExitCode()).isZero();
            Thread.sleep(25_000);

            assertThat(events(filebeat)).extracting(event -> event.path("log_source").asText() + " "
                            + event.path("stream").asText() + " " + event.path("message").asText())
                    .containsExactlyInAnyOrder(
                            "app stdout app-first",
                            "app stdout app-split-over-three-lines",
                            "app stderr app-stderr",
                            "app stdout app-rotated",
                            "app stdout app-compressed",
                            "app stdout notification-line",
                            "app stdout dm-line",
                            "nginx stdout gateway-line");
        }
    }

    private static List<JsonNode> events(GenericContainer<?> filebeat) throws JsonProcessingException {
        List<JsonNode> events = new ArrayList<>();
        for (String line : filebeat.getLogs(OutputFrame.OutputType.STDOUT).split("\n")) {
            if (line.startsWith("{")) {
                events.add(JSON.readTree(line));
            }
        }
        return events;
    }

    /** containerd가 /var/log/pods에 쓰는 형식. P는 16KB에서 잘린 줄의 앞부분이다 */
    private static String cri(String stream, String tag, String content) {
        return "2026-12-28T01:02:03.123456789Z " + stream + " " + tag + " " + content + "\n";
    }

    private static byte[] gzip(String content) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(bytes)) {
            out.write(content.getBytes(UTF_8));
        }
        return bytes.toByteArray();
    }
}
