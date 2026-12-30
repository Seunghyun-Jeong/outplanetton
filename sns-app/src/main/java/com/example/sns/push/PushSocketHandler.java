package com.example.sns.push;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * 서버 푸시 WebSocket 핸들러.
 * 새 채팅 메시지나 알림처럼 "생겼다"는 사실을 접속 중인 유저에게 밀어준다.
 * 세션은 이 서버의 메모리에만 있다. 서비스 코드는 이것을 직접 부르지 않고 PushPublisher로 발행한다.
 * 클라이언트가 서버로 보내는 것은 하트비트 응답(pong)뿐이고, 쓰기는 REST 그대로다.
 *
 * 같은 유저가 탭을 여러 개 열 수 있으므로 유저당 세션을 Set으로 들고 있는다.
 */
@Component
@RequiredArgsConstructor
public class PushSocketHandler extends TextWebSocketHandler {
    private final ObjectMapper objectMapper;

    /** 하트비트를 보내는 주기 */
    private static final long PING_INTERVAL_MS = 30_000L;

    /**
     * 이 시간 동안 응답이 없으면 죽은 연결로 본다.
     * 주기의 3배로 잡아 한두 번의 일시적 지연으로는 끊기지 않게 한다.
     */
    private static final long DEAD_AFTER_MS = PING_INTERVAL_MS * 3;

    /** 접속 중인 유저 id → 그 유저의 소켓 세션들 */
    private final Map<Long, Set<WebSocketSession>> sessions = new ConcurrentHashMap<>();

    /** 세션별 마지막 응답 시각. 값이 오래되면 연결이 죽은 것으로 판단한다 */
    private final Map<WebSocketSession, Long> lastSeen = new ConcurrentHashMap<>();

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Long userId = (Long) session.getAttributes().get("userId");
        if (userId == null) {
            return;
        }
        sessions.computeIfAbsent(userId, k -> new CopyOnWriteArraySet<>()).add(session);
        lastSeen.put(session, System.currentTimeMillis());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        lastSeen.remove(session);

        Long userId = (Long) session.getAttributes().get("userId");
        if (userId == null) {
            return;
        }
        Set<WebSocketSession> userSessions = sessions.get(userId);
        if (userSessions != null) {
            userSessions.remove(session);
            if (userSessions.isEmpty()) {
                sessions.remove(userId);
            }
        }
    }

    /** 클라이언트가 보내는 것은 하트비트 응답뿐이다 */
    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        if (message.getPayload().contains("\"pong\"")) {
            lastSeen.put(session, System.currentTimeMillis());
        }
    }

    /**
     * 주기적으로 하트비트를 보낸다.
     * 이유가 두 가지다.
     * 1. 이 소켓은 푸시 전용이라 대화가 없으면 트래픽이 0인데,
     *    프록시나 로드밸런서는 일정 시간 조용한 연결을 끊는다. 주기적 신호로 그것을 막는다.
     * 2. 응답이 끊긴 세션을 찾아내 정리한다. 연결이 실제로는 죽었는데
     *    양쪽 모두 살아 있다고 믿는 상태가 생길 수 있기 때문이다.
     */
    @Scheduled(fixedRate = PING_INTERVAL_MS)
    public void sendHeartbeat() {
        long now = System.currentTimeMillis();

        for (Set<WebSocketSession> userSessions : sessions.values()) {
            for (WebSocketSession session : userSessions) {
                Long seen = lastSeen.get(session);

                // 오래 응답이 없으면 죽은 연결로 보고 닫는다.
                // 닫아야 클라이언트도 재연결과 폴링을 다시 시작할 수 있다.
                if (seen != null && now - seen > DEAD_AFTER_MS) {
                    closeQuietly(session, CloseStatus.SESSION_NOT_RELIABLE);
                    continue;
                }

                try {
                    if (session.isOpen()) {
                        send(session, new TextMessage("{\"type\":\"ping\"}"));
                    }
                } catch (IOException e) {
                    closeQuietly(session, CloseStatus.SESSION_NOT_RELIABLE);
                }
            }
        }
    }

    private void closeQuietly(WebSocketSession session, CloseStatus status) {
        try {
            // send의 잠금을 잡지 않는다. 죽은 연결에 보내다 멈춘 스레드를 기다리면 하트비트와 푸시 수신 스레드까지 멈춘다
            session.close(status);
        } catch (IOException ignored) {
            // 이미 끊긴 세션이면 닫기도 실패할 수 있다. afterConnectionClosed 에서 정리된다.
        }
    }

    /**
     * 푸시 수신 스레드, 알림 배지 스레드, 하트비트 스레드가 같은 세션에 보낼 수 있다. 세션은 동시 전송을 받지 않아
     * (전송 중 상태 예외) 세션마다 한 번에 하나씩 보낸다.
     */
    private void send(WebSocketSession session, TextMessage message) throws IOException {
        synchronized (session) {
            session.sendMessage(message);
        }
    }

    /**
     * 이 서버에 있는 그 사람의 세션을 모두 닫는다. 브라우저는 스스로 다시 연결하므로 새 쿠키를 받은 기기만 다시 붙는다.
     * 하나라도 있었으면 true
     */
    boolean closeLocal(Long userId) {
        Set<WebSocketSession> userSessions = sessions.get(userId);
        if (userSessions == null || userSessions.isEmpty()) {
            return false;
        }
        userSessions.forEach(session -> closeQuietly(session, CloseStatus.POLICY_VIOLATION));
        return true;
    }

    /** 이 사람의 세션이 이 서버에 있는지 */
    boolean hasSession(Long userId) {
        Set<WebSocketSession> userSessions = sessions.get(userId);
        return userSessions != null && !userSessions.isEmpty();
    }

    /** 이 서버에 접속한 소켓 세션 수 */
    public int sessionCount() {
        return lastSeen.size();
    }

    /**
     * 이 서버에 접속 중이면 밀어주고, 아니면 조용히 넘어간다 (데이터는 DB에 있으니 다음 접속 때 보인다).
     * 다른 서버에 접속한 사람에게는 가지 않으므로 Redis에서 받은 PushSubscriber만 부른다.
     * 한 세션이라도 실제로 보냈으면 true를 돌려준다. 알림 푸시 지연을 잴 때 실제로 받은 사람만 세려는 것이다.
     *
     * 보낼 내용은 만드는 방법(payload)으로 받아서 접속 중일 때만 만든다. 배지 숫자처럼 만드는 데
     * 쿼리가 드는 내용을 값으로 받으면, 받을 사람이 없어도 호출하기 전에 이미 계산돼 버린다.
     */
    public boolean deliverLocal(Long userId, Supplier<?> payload) {
        Set<WebSocketSession> userSessions = sessions.get(userId);
        if (userSessions == null || userSessions.isEmpty()) {
            return false;
        }

        String json;
        try {
            json = objectMapper.writeValueAsString(payload.get());
        } catch (IOException e) {
            return false;
        }

        boolean sent = false;
        for (WebSocketSession session : userSessions) {
            try {
                if (session.isOpen()) {
                    send(session, new TextMessage(json));
                    sent = true;
                }
            } catch (IOException e) {
                // 이 세션만 실패한 것이므로 나머지 세션 전송은 계속한다
            }
        }
        return sent;
    }
}
