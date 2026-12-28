package com.example.sns.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.web.client.RestClient;

class NotificationClientTest {

    @Test
    @DisplayName("요청 안에서 부르면 요청 ID를 헤더로 넘기고, 요청 밖에서 부르면 헤더를 붙이지 않는다")
    void 요청_ID를_넘긴다() throws IOException {
        List<String> received = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            received.add(exchange.getRequestHeaders().getFirst("X-Request-Id"));
            byte[] body = "{\"count\":0}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            NotificationClient client = new NotificationClient(RestClient.builder(),
                    "http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(5), Duration.ofSeconds(5));

            try (MDC.MDCCloseable ignored = MDC.putCloseable("http.request.id", "a".repeat(32))) {
                client.unreadCount(1L);
            }
            client.unreadCount(1L);
        } finally {
            server.stop(0);
        }

        assertThat(received).containsExactly("a".repeat(32), null);
    }
}
