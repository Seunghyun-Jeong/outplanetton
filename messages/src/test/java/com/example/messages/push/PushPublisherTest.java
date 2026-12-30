package com.example.messages.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.LocalDateTime;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 푸시는 커밋 뒤에만 나가고, 발행이 실패해도 요청을 실패시키지 않는다.
 */
class PushPublisherTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final PushPublishMetrics metrics = new PushPublishMetrics(registry);
    private final PushPublisher publisher = new PushPublisher(redis, objectMapper, metrics);

    @AfterEach
    void clearTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("트랜잭션이 없으면 바로 발행한다")
    void 트랜잭션이_없으면_바로_발행한다() {
        publisher.chatBadge(1L);

        verify(redis).convertAndSend(eq(PushMessage.CHANNEL), anyString());
    }

    @Test
    @DisplayName("트랜잭션 안에서는 커밋 전에 발행하지 않고 커밋 뒤에 발행한다")
    void 커밋_뒤에_발행한다() {
        TransactionSynchronizationManager.initSynchronization();

        publisher.chatBadge(1L);
        verify(redis, never()).convertAndSend(anyString(), anyString());

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(redis).convertAndSend(eq(PushMessage.CHANNEL), anyString());
    }

    @Test
    @DisplayName("롤백되면 발행하지 않는다")
    void 롤백되면_발행하지_않는다() {
        TransactionSynchronizationManager.initSynchronization();

        publisher.chatBadge(1L);
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        verify(redis, never()).convertAndSend(anyString(), anyString());
    }

    @Test
    @DisplayName("Redis 발행이 실패해도 예외를 던지지 않고 실패 건수만 센다")
    void 발행이_실패해도_예외를_던지지_않는다() {
        doThrow(new RedisConnectionFailureException("끊김")).when(redis).convertAndSend(anyString(), anyString());

        assertThatCode(() -> publisher.chatBadge(1L)).doesNotThrowAnyException();

        assertThat(registry.get("push.publish").tag("result", "failed").counter().count()).isEqualTo(1);
        assertThat(registry.get("push.publish").tag("result", "ok").counter().count()).isZero();
    }

    @Test
    @DisplayName("알림 배지 신호에는 받는 사람과 알림이 생긴 시각이 실리고 숫자는 싣지 않는다")
    void 알림_배지_신호의_내용() throws Exception {
        LocalDateTime occurredAt = LocalDateTime.now().minusSeconds(1);

        publisher.notificationBadge(7L, occurredAt);

        PushMessage sent = published();
        assertThat(sent.userId()).isEqualTo(7L);
        assertThat(sent.kind()).isEqualTo(PushMessage.Kind.NOTIFICATION_BADGE);
        assertThat(sent.occurredAt()).isEqualTo(occurredAt);
        assertThat(sent.content() == null || sent.content().isNull()).isTrue();   // 숫자는 싣지 않는다
        assertThat(registry.get("push.publish").tag("result", "ok").counter().count()).isEqualTo(1);
    }

    @Test
    @DisplayName("내용 그대로 보내는 푸시는 내용을 JSON으로 싣는다")
    void 내용_푸시의_내용() throws Exception {
        publisher.content(7L, Map.of("type", "chat-read", "roomId", 10));

        PushMessage sent = published();
        assertThat(sent.kind()).isEqualTo(PushMessage.Kind.CONTENT);
        assertThat(sent.content()).isEqualTo(objectMapper.readTree("{\"type\":\"chat-read\",\"roomId\":10}"));
    }

    @Test
    @DisplayName("소켓 닫기 신호에는 받는 사람만 싣는다")
    void 소켓_닫기_신호의_내용() throws Exception {
        publisher.closeSockets(7L);

        PushMessage sent = published();
        assertThat(sent.userId()).isEqualTo(7L);
        assertThat(sent.kind()).isEqualTo(PushMessage.Kind.CLOSE_SOCKETS);
    }

    private PushMessage published() throws Exception {
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(eq(PushMessage.CHANNEL), json.capture());
        return objectMapper.readValue(json.getValue(), PushMessage.class);
    }
}
