package com.example.sns.support;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.sns.push.PushSocketHandler;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.stream.Stream;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/** 푸시 테스트용 mock 소켓 세션. 서버의 핸들러에 붙이고 그 세션으로 나간 메시지를 모은다 */
public class FakeSocketSession {

    private final List<String> received = new CopyOnWriteArrayList<>();
    private final Set<String> sendingThreads = new CopyOnWriteArraySet<>();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private volatile boolean closed;
    private WebSocketSession session;

    public static FakeSocketSession connect(PushSocketHandler handler, Long userId) {
        FakeSocketSession fake = new FakeSocketSession();
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getAttributes()).thenReturn(Map.of("userId", userId));
        when(session.isOpen()).thenAnswer(invocation -> !fake.closed);
        try {
            doAnswer(invocation -> {
                fake.closed = true;
                return null;
            }).when(session).close(any(CloseStatus.class));
            doAnswer(invocation -> {
                fake.received.add(((TextMessage) invocation.getArgument(0)).getPayload());
                fake.sendingThreads.add(Thread.currentThread().getName());
                return null;
            }).when(session).sendMessage(any(TextMessage.class));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        handler.afterConnectionEstablished(session);
        fake.session = session;
        return fake;
    }

    /** 핸들러에 붙은 세션. 핸들러는 이 객체를 잠그고 보낸다 */
    public WebSocketSession session() {
        return session;
    }

    /** 서버가 이 세션을 닫았는지 */
    public boolean closed() {
        return closed;
    }

    /** 받은 메시지. 하트비트 ping은 뺀다 */
    public Stream<JsonNode> messages() {
        return received.stream().map(this::parse).filter(n -> !n.get("type").asText().equals("ping"));
    }

    public List<String> types() {
        return messages().map(n -> n.get("type").asText()).toList();
    }

    public Set<String> sendingThreads() {
        return sendingThreads;
    }

    private JsonNode parse(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
