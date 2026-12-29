package com.example.sns;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.MountableFile;

/**
 * logging/logstash/pipeline/filter.conf를 그대로 올려 확인한다. 이미지는 docker-compose.yml과 같게 둔다.
 *
 * 입력과 출력만 표준 입출력으로 바꾼다. Logstash는 뜨는 데 오래 걸려서 샘플을 한꺼번에 넣고 한 번만 돌린 뒤,
 * 샘플마다 붙인 sample 필드로 결과를 나눠 본다. 저장되면 안 되는 값에는 모두 secret을 넣었다.
 */
class LogstashFilterTest {

    private static final String IMAGE = "docker.elastic.co/logstash/logstash:9.5.9";
    private static final String ID = "0123456789abcdef0123456789abcdef";
    private static final String POD_ID = "fedcba9876543210fedcba9876543210";
    private static final String IPV4 = "203.0.113.77";
    private static final String IPV6 = "2001:db8:abcd:1234:5678:9abc:def0:42";

    private static final String NOT_ADDRESSES =
            "at 01:02:03 nginx/1.27.5 OpenSSL 3.0.13 port :443 std::bad_alloc 999.1.1.1";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, JsonNode> EVENTS = new LinkedHashMap<>();
    private static String containerLogs;

    @BeforeAll
    static void run() throws JsonProcessingException {
        List<String> input = new ArrayList<>();
        input.add(nginx("accessIpv4", access(IPV4, "\"192.168.65.254:8080\" \"0.120\"")));
        input.add(nginx("accessIpv6", access(IPV6, "\"-\" \"-\"")));
        input.add(nginx("accessRetries", access(IPV4, "\"10.0.0.1:8080, 10.0.0.2:8080\" \"0.001, -\"")));
        input.add(nginx("accessUnmaskableIp", access("unix:secret-socket", "\"-\" \"-\"")));
        input.add(nginx("errorUpstream", "2026/12/28 01:02:03 [error] 29#29: *1 connect() failed (111: Connection"
                + " refused) while connecting to upstream, client: " + IPV4 + ", server: , request: \"GET /search?q="
                + "secret-query HTTP/1.1\", upstream: \"http://192.168.65.254:8080/search?q=secret-query\", host: "
                + "\"secret-host:8000\", referrer: \"http://localhost:8000/?q=secret-referrer\""));
        input.add(nginx("errorQueryInMessage", "2026/12/28 01:02:03 [error] 29#29: *2 open() \"/usr/share/nginx/a?"
                + "token=secret-message\" failed (2: No such file or directory), client: " + IPV6 + ", server: "
                + "localhost, request: \"POST /a?token=secret-message HTTP/1.1\", host: \"localhost\""));
        input.add(nginx("errorWithoutClient", "2026/12/28 01:02:03 [notice] 1#1: start worker processes"));
        input.add(nginx("gateway", "time=2026-12-28T01:02:03.456Z level=INFO msg=\"Starting NGINX agent\" "
                + "path=/secret-path"));
        input.add(nginx("unknown", "secret-unknown from " + IPV4));
        // NGF의 nginx는 info 수준까지 남겨 ", client: " 형식이 아닌 줄의 본문에도 IP가 있다
        input.add(nginx("errorClientClosed", "2026/12/28 01:02:03 [info] 1732#1732: *244 client " + IPV4
                + " closed keepalive connection"));
        input.add(nginx("errorAddresses", "2026/12/28 01:02:03 [info] 7#7: peer " + IPV4 + ":443, [" + IPV6
                + "]:443, " + IPV6 + ":443, " + IPV6 + ": reset by " + IPV6 + "."));
        input.add(nginx("errorNotAddresses", "2026/12/28 01:02:03 [info] 7#7: " + NOT_ADDRESSES));
        input.add(nginx("gatewayAddress", "time=2026-12-28T01:02:03.456Z level=INFO msg=\"Connected to " + IPV4
                + ":8443\""));
        input.add(sample("brokenJson", "app", "{\"@timestamp\":\"2026-12-28T01:02:03Z\",\"message\":\"secret-broken"));
        input.add(sample("app", "app", "{\"@timestamp\":\"2026-12-28T01:02:03.123456789Z\",\"log.level\":\"INFO\","
                + "\"process.pid\":7,\"service.name\":\"sns\",\"log.logger\":\"com.example.sns.Sample\","
                + "\"message\":\"좋아요 반영\",\"ecs.version\":\"8.11\",\"http.request.id\":\"" + ID + "\"}"));
        // 쿠버네티스 파드의 로그. CRI 접두사는 Filebeat가 떼고 stream 필드를 붙여 보낸다(FilebeatPodLogTest)
        input.add(pod("podApp", "app", "stdout", "{\"@timestamp\":\"2026-12-28T01:02:03.200Z\",\"log.level\":"
                + "\"INFO\",\"service.name\":\"sns\",\"message\":\"파드 요청 처리\",\"http.request.id\":\""
                + POD_ID + "\"}"));
        input.add(pod("podGatewayAccess", "nginx", "stdout",
                access(IPV4, "\"10.42.0.9:8080\" \"0.010\"").replace(ID, POD_ID)
                        .replace("\"/api/posts\"", "\"/api/posts?q=secret-pod-query\"")));
        input.add(pod("podGatewayError", "nginx", "stderr", "2026/12/28 01:02:03 [error] 29#29: *3 connect()"
                + " failed while connecting to upstream, client: " + IPV4 + ", server: secret-host, request: "
                + "\"GET /api/posts?token=secret-token HTTP/1.1\", upstream: \"http://10.42.0.9:8080/api/posts\""));
        input.add(pod("podJvm", "app", "stderr", "Picked up JAVA_TOOL_OPTIONS: -Dsecret-option=1"));

        try (GenericContainer<?> logstash = new GenericContainer<>(IMAGE)
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("..", "logging", "logstash", "pipeline",
                        "filter.conf")), "/tmp/pipeline/filter.conf")
                .withCopyToContainer(Transferable.of("input { stdin { codec => json_lines } }"),
                        "/tmp/pipeline/input.conf")
                .withCopyToContainer(Transferable.of("output { stdout { codec => json_lines } }"),
                        "/tmp/pipeline/output.conf")
                .withCopyToContainer(Transferable.of(String.join("\n", input) + "\n"), "/tmp/samples.jsonl")
                .withEnv("LS_JAVA_OPTS", "-Xms512m -Xmx512m")
                .withCommand("sh", "-c", "logstash -f /tmp/pipeline -w 1 < /tmp/samples.jsonl")
                .withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofMinutes(3)))) {
            logstash.start();
            containerLogs = logstash.getLogs();
        }
        for (String line : containerLogs.split("\n")) {
            if (line.startsWith("{")) {
                JsonNode event = JSON.readTree(line);
                EVENTS.put(event.path("sample").asText(), event);
            }
        }
    }

    @Test
    @DisplayName("nginx 접속 로그는 ECS 필드와 타입으로 나뉜다")
    void 접속_로그_필드() {
        JsonNode event = event("accessIpv4");

        assertThat(event.path("@timestamp").asText()).startsWith("2026-12-28T01:02:03");
        assertThat(event.at("/http/request/id").asText()).isEqualTo(ID);
        assertThat(event.at("/http/request/method").asText()).isEqualTo("GET");
        assertThat(event.at("/url/path").asText()).isEqualTo("/api/posts");
        assertThat(event.at("/http/response/status_code").isIntegralNumber()).isTrue();
        assertThat(event.at("/http/response/status_code").asInt()).isEqualTo(200);
        assertThat(event.at("/http/response/body/bytes").isIntegralNumber()).isTrue();
        assertThat(event.at("/http/response/body/bytes").asInt()).isEqualTo(512);
        assertThat(event.at("/event/duration").isIntegralNumber()).isTrue();
        assertThat(event.at("/event/duration").asLong()).isEqualTo(123_000_000L);
        assertThat(event.at("/nginx/upstream/address").toString()).isEqualTo("[\"192.168.65.254:8080\"]");
        assertThat(event.at("/nginx/upstream/response_time").toString()).isEqualTo("[0.12]");
        assertThat(event.at("/user_agent/original").asText()).isEqualTo("Mozilla/5.0 (X11)");
        assertThat(event.at("/event/dataset").asText()).isEqualTo("nginx.access");
        assertThat(event.at("/service/name").asText()).isEqualTo("nginx");
    }

    @Test
    @DisplayName("IPv4는 /24, IPv6는 /48로 마스킹하고 마스킹하지 못하면 저장하지 않는다")
    void IP_마스킹() {
        assertThat(event("accessIpv4").at("/source/ip").asText()).isEqualTo("203.0.113.0");
        assertThat(event("accessIpv6").at("/source/ip").asText()).isEqualTo("2001:db8:abcd::");
        assertThat(event("errorUpstream").at("/source/ip").asText()).isEqualTo("203.0.113.0");
        assertThat(event("errorQueryInMessage").at("/source/ip").asText()).isEqualTo("2001:db8:abcd::");
        assertThat(event("accessUnmaskableIp").has("source")).isFalse();
        assertThat(event("accessUnmaskableIp").at("/url/path").asText()).isEqualTo("/api/posts");
    }

    @Test
    @DisplayName("nginx 로그 본문의 IP도 같은 규칙으로 마스킹하고, IP가 아닌 값은 바꾸지 않는다")
    void 본문의_IP_마스킹() {
        assertThat(event("errorClientClosed").path("message").asText())
                .isEqualTo("client 203.0.113.0 closed keepalive connection");
        assertThat(event("errorAddresses").path("message").asText()).isEqualTo("peer 203.0.113.0:443, "
                + "[2001:db8:abcd::]:443, 2001:db8:abcd:::443, 2001:db8:abcd::: reset by 2001:db8:abcd::.");
        assertThat(event("errorNotAddresses").path("message").asText()).isEqualTo(NOT_ADDRESSES);
        assertThat(event("gatewayAddress").path("message").asText()).isEqualTo("Connected to 203.0.113.0:8443");
    }

    @Test
    @DisplayName("upstream이 없으면 필드를 만들지 않고, 여러 개면 배열로 나눈다")
    void upstream() {
        assertThat(event("accessIpv6").has("nginx")).isFalse();
        assertThat(event("accessRetries").at("/nginx/upstream/address").toString())
                .isEqualTo("[\"10.0.0.1:8080\",\"10.0.0.2:8080\"]");
        assertThat(event("accessRetries").at("/nginx/upstream/response_time").toString()).isEqualTo("[0.001]");
    }

    @Test
    @DisplayName("error_log는 쿼리 문자열, referrer, host를 버리고 필요한 필드만 남긴다")
    void 에러_로그() {
        JsonNode event = event("errorUpstream");

        assertThat(event.path("@timestamp").asText()).startsWith("2026-12-28T01:02:03");
        assertThat(event.at("/log/level").asText()).isEqualTo("ERROR");
        assertThat(event.path("message").asText())
                .isEqualTo("connect() failed (111: Connection refused) while connecting to upstream");
        assertThat(event.at("/http/request/method").asText()).isEqualTo("GET");
        assertThat(event.at("/url/path").asText()).isEqualTo("/search");
        assertThat(event.at("/nginx/upstream/address").toString()).isEqualTo("[\"192.168.65.254:8080\"]");
        assertThat(event.at("/event/dataset").asText()).isEqualTo("nginx.error");
        assertThat(event.at("/service/name").asText()).isEqualTo("nginx");
        assertThat(event("errorQueryInMessage").path("message").asText())
                .startsWith("open() \"/usr/share/nginx/a ").contains("No such file or directory");
        assertThat(event("errorWithoutClient").path("message").asText()).isEqualTo("start worker processes");
        assertThat(event("errorWithoutClient").at("/log/level").asText()).isEqualTo("NOTICE");
    }

    @Test
    @DisplayName("Gateway 자체 로그는 level과 msg만 남긴다")
    void Gateway_로그() {
        JsonNode event = event("gateway");

        assertThat(event.path("@timestamp").asText()).isEqualTo("2026-12-28T01:02:03.456Z");
        assertThat(event.at("/log/level").asText()).isEqualTo("INFO");
        assertThat(event.path("message").asText()).isEqualTo("Starting NGINX agent");
        assertThat(event.at("/event/dataset").asText()).isEqualTo("nginx.gateway");
    }

    @Test
    @DisplayName("알 수 없는 줄과 깨진 JSON은 원문 없이 실패 태그만 남긴다")
    void 파싱_실패() {
        for (String name : List.of("unknown", "brokenJson")) {
            assertThat(event(name).fieldNames()).toIterable()
                    .containsExactlyInAnyOrder("@timestamp", "sample", "tags");
            assertThat(event(name).path("tags").toString()).isEqualTo("[\"parse_failure\"]");
        }
    }

    @Test
    @DisplayName("앱 JSON은 필드로 펼치고 @timestamp는 앱 로그의 시각이다")
    void 앱_로그() {
        JsonNode event = event("app");

        assertThat(event.path("@timestamp").asText()).startsWith("2026-12-28T01:02:03.123");
        assertThat(event.at("/http/request/id").asText()).isEqualTo(ID);
        assertThat(event.at("/log/level").asText()).isEqualTo("INFO");
        assertThat(event.at("/log/logger").asText()).isEqualTo("com.example.sns.Sample");
        assertThat(event.at("/service/name").asText()).isEqualTo("sns");
        assertThat(event.path("message").asText()).isEqualTo("좋아요 반영");
    }

    @Test
    @DisplayName("결과 이벤트와 Logstash 로그에 원문, 쿼리 문자열, 원래 IP, Filebeat 필드가 없다")
    void 남으면_안_되는_값() {
        assertThat(EVENTS).hasSize(19);
        assertThat(containerLogs).doesNotContain("secret", IPV4, IPV6);
        EVENTS.values().forEach(event -> assertThat(event.toString())
                .doesNotContain("\"original\":\"2026", "\"agent\":{", "\"host\"", "\"input\"", "\"offset\"",
                        "log_source", "\"stream\"", "@version"));
    }

    @Test
    @DisplayName("파드 로그는 stream 필드 없이 저장되고, 요청 ID 하나로 Gateway와 앱 로그가 이어진다")
    void 파드_로그() {
        for (String name : List.of("podApp", "podGatewayAccess", "podGatewayError", "podJvm")) {
            assertThat(event(name).has("stream")).as(name).isFalse();
        }
        assertThat(EVENTS.values().stream()
                .filter(event -> event.at("/http/request/id").asText().equals(POD_ID))
                .map(event -> event.at("/service/name").asText()))
                .containsExactlyInAnyOrder("sns", "nginx");
        assertThat(event("podGatewayAccess").at("/source/ip").asText()).isEqualTo("203.0.113.0");
        assertThat(event("podGatewayAccess").at("/url/path").asText()).isEqualTo("/api/posts");
        assertThat(event("podGatewayError").at("/event/dataset").asText()).isEqualTo("nginx.error");
        assertThat(event("podGatewayError").at("/source/ip").asText()).isEqualTo("203.0.113.0");
        assertThat(event("podGatewayError").at("/url/path").asText()).isEqualTo("/api/posts");
        assertThat(event("podJvm").path("tags").toString()).isEqualTo("[\"parse_failure\"]");
        assertThat(event("podJvm").has("message")).isFalse();
    }

    private static JsonNode event(String name) {
        assertThat(EVENTS).containsKey(name);
        return EVENTS.get(name);
    }

    private static String access(String ip, String upstream) {
        return "2026-12-28T01:02:03+00:00 " + ID + " " + ip + " GET \"/api/posts\" 200 512 0.123 " + upstream
                + " \"Mozilla/5.0 (X11)\"";
    }

    private static String nginx(String name, String line) throws JsonProcessingException {
        return sample(name, "nginx", line);
    }

    private static String pod(String name, String source, String stream, String line) throws JsonProcessingException {
        ObjectNode event = (ObjectNode) JSON.readTree(sample(name, source, line));
        return JSON.writeValueAsString(event.put("stream", stream));
    }

    /** Filebeat가 보내는 모양. 원문 사본(event.original)과 Filebeat의 필드까지 넣어 지워지는지 본다 */
    private static String sample(String name, String source, String line) throws JsonProcessingException {
        return JSON.writeValueAsString(Map.of(
                "sample", name,
                "log_source", source,
                "message", line,
                "event", Map.of("original", line),
                "agent", Map.of("type", "filebeat"),
                "host", Map.of("name", "filebeat"),
                "input", Map.of("type", "filestream"),
                "log", Map.of("offset", 1)));
    }
}
