package com.example.sns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.messages.push.PushPublishMetrics;
import com.example.messages.push.PushPublisher;
import com.example.sns.client.NotificationClient;
import com.example.sns.entity.User;
import com.example.sns.exception.NotificationUnavailableException;
import com.example.sns.push.PushSocketHandler;
import com.example.sns.support.FakeSocketSession;
import com.example.sns.support.TestUsers;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 알림 앱이 꺼진 것이 아니라 연결은 받고 답은 하지 않을 때. 본 앱의 다른 일이 같이 느려지면 안 된다.
 */
@SpringBootTest
@AutoConfigureMockMvc
// 본 앱은 발행하지 않는다. 알림 앱과 DM 앱 대신 발행하려고 테스트가 더한다
@Import({PushPublisher.class, PushPublishMetrics.class})
class NotificationUnresponsiveTest {

    private static final ServerSocket SILENT = openSilentServer();
    private static final List<Socket> ACCEPTED = new CopyOnWriteArrayList<>();

    @DynamicPropertySource
    static void silentNotificationApp(DynamicPropertyRegistry registry) {
        registry.add("notification.client.base-url", () -> "http://127.0.0.1:" + SILENT.getLocalPort());
    }

    @AfterAll
    static void close() throws IOException {
        SILENT.close();
        for (Socket socket : ACCEPTED) {
            socket.close();
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private NotificationClient notificationClient;

    @Autowired
    private PushSocketHandler socketHandler;

    @Autowired
    private PushPublisher pushPublisher;

    @Autowired
    private MeterRegistry registry;

    @Test
    @Transactional
    @DisplayName("페이지는 알림 앱을 부르지 않고 열리고, 안 읽은 수 API는 타임아웃 뒤 503을 준다")
    void 페이지는_열리고_알림_수만_503() throws Exception {
        User me = testUsers.create("nrme");
        int before = ACCEPTED.size();

        mockMvc.perform(get("/").cookie(testUsers.cookie(me))).andExpect(status().isOk());
        assertThat(ACCEPTED).hasSize(before);

        long started = System.nanoTime();
        mockMvc.perform(get("/api/notifications/unread-count").cookie(testUsers.cookie(me)))
                .andExpect(status().isServiceUnavailable());
        // 연결 0.2초 + 응답 0.5초에 여유를 둔 값
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
    }

    // 타임아웃 예외의 종류가 스레드 경합에 따라 달라져서, 한 번씩 부르면 거의 드러나지 않고 동시에 불러야 재현된다
    @Test
    @DisplayName("여러 요청이 동시에 타임아웃돼도 모두 NotificationUnavailableException으로 바뀐다")
    void 동시에_타임아웃돼도_예외는_하나다() throws Exception {
        List<Callable<Throwable>> calls = Collections.nCopies(40, () -> catchThrowable(() -> notificationClient.unreadCount(1L)));
        try (ExecutorService executor = Executors.newFixedThreadPool(20)) {
            for (Future<Throwable> thrown : executor.invokeAll(calls)) {
                assertThat(thrown.get()).isInstanceOf(NotificationUnavailableException.class);
            }
        }
    }

    @Test
    @DisplayName("알림 배지를 세지 못해 기다리는 동안에도 DM 푸시는 바로 간다")
    void DM_푸시는_기다리지_않는다() {
        Long userId = 987_654L;
        FakeSocketSession session = FakeSocketSession.connect(socketHandler, userId);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(registry.get("push.subscribed").gauge().value()).isEqualTo(1));

        // 수신 스레드에서 셌다면 타임아웃 0.5초 * 10건만큼 DM이 밀린다
        for (int i = 0; i < 10; i++) {
            pushPublisher.notificationBadge(userId, null);
        }
        pushPublisher.content(userId, Map.of("type", "chat-message"));

        await().atMost(Duration.ofSeconds(2)).untilAsserted(() ->
                assertThat(session.types()).containsExactly("chat-message"));
    }

    private static ServerSocket openSilentServer() {
        try {
            ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread acceptor = new Thread(() -> {
                while (!server.isClosed()) {
                    try {
                        ACCEPTED.add(server.accept());
                    } catch (IOException e) {
                        return;
                    }
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
