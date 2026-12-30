package com.example.sns.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.sns.support.FakeSocketSession;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * 이 서버의 소켓 세션으로 보내는 일. 보낼 내용은 받을 사람이 이 서버에 접속해 있을 때만 만든다.
 * 배지 숫자처럼 만드는 데 쿼리가 드는 내용이 아무도 받지 않는데 계산되면 안 된다.
 */
class PushSocketHandlerTest {

    private final PushSocketHandler handler = new PushSocketHandler(new ObjectMapper());
    private final AtomicInteger made = new AtomicInteger();

    @Test
    @DisplayName("받을 사람이 접속해 있지 않으면 보낼 내용을 만들지도 않는다")
    void 접속하지_않았으면_만들지_않는다() {
        handler.deliverLocal(1L, this::badge);

        assertThat(made.get()).isZero();
    }

    @Test
    @DisplayName("받을 사람이 접속해 있으면 내용을 만들어 보낸다")
    void 접속해_있으면_만들어_보낸다() throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("userId", 1L);
        when(session.getAttributes()).thenReturn(attributes);
        when(session.isOpen()).thenReturn(true);
        handler.afterConnectionEstablished(session);

        handler.deliverLocal(1L, this::badge);

        assertThat(made.get()).isEqualTo(1);
        verify(session).sendMessage(any(TextMessage.class));
    }

    @Test
    @DisplayName("접속하지 않은 사람에게는 보내지 않았다고 알려 준다")
    void 접속하지_않았으면_false를_돌려준다() {
        assertThat(handler.deliverLocal(1L, this::badge)).isFalse();
    }

    @Test
    @DisplayName("접속한 사람에게 실제로 보냈으면 true를 돌려준다")
    void 보냈으면_true를_돌려준다() throws Exception {
        connect(openSession());

        assertThat(handler.deliverLocal(1L, this::badge)).isTrue();
    }

    @Test
    @DisplayName("세션이 닫혀 있어 아무것도 보내지 못했으면 false를 돌려준다")
    void 닫힌_세션만_있으면_false를_돌려준다() {
        WebSocketSession closed = openSession();
        when(closed.isOpen()).thenReturn(false);
        connect(closed);

        assertThat(handler.deliverLocal(1L, this::badge)).isFalse();
    }

    @Test
    @DisplayName("접속한 세션 수를 센다")
    void 세션_수를_센다() {
        WebSocketSession first = openSession();
        connect(first);
        connect(openSession());
        assertThat(handler.sessionCount()).isEqualTo(2);

        handler.afterConnectionClosed(first, org.springframework.web.socket.CloseStatus.NORMAL);

        assertThat(handler.sessionCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("보내는 중에 멈춘 세션이 있어도 닫기는 기다리지 않는다")
    void 보내는_중인_세션도_바로_닫는다() throws Exception {
        FakeSocketSession fake = FakeSocketSession.connect(handler, 1L);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            // 죽은 연결에 send하다 멈춘 스레드처럼 세션 잠금을 잡고 있는다
            executor.submit(() -> {
                synchronized (fake.session()) {
                    locked.countDown();
                    release.await();
                }
                return null;
            });
            assertThat(locked.await(2, TimeUnit.SECONDS)).isTrue();

            Future<Boolean> closing = executor.submit(() -> handler.closeLocal(1L));

            assertThat(closing).succeedsWithin(Duration.ofSeconds(2)).isEqualTo(true);
            assertThat(fake.closed()).isTrue();
        } finally {
            release.countDown();
            executor.shutdown();
        }
    }

    private WebSocketSession openSession() {
        WebSocketSession session = mock(WebSocketSession.class);
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("userId", 1L);
        when(session.getAttributes()).thenReturn(attributes);
        when(session.isOpen()).thenReturn(true);
        return session;
    }

    private void connect(WebSocketSession session) {
        handler.afterConnectionEstablished(session);
    }

    private Map<String, Object> badge() {
        made.incrementAndGet();
        return Map.of("type", "noti-badge", "count", 3);
    }
}
