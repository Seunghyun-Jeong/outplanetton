package com.example.sns.push;

import com.example.messages.push.PushMessage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * 서버마다 푸시 채널을 구독하는 컨테이너.
 *
 * 받은 푸시는 스레드 하나가 도착한 순서대로 처리한다. 컨테이너의 기본 실행기는 메시지마다 새 스레드를 만들어서
 * 같은 사람에게 간 DM 두 개가 뒤바뀌거나, 배지를 동시에 세어 옛 숫자가 나중에 나갈 수 있고, 몰리면 스레드도 끝없이 늘어난다.
 * 서버당 받는 푸시가 초당 수십~수백 건이고 세는 쿼리는 인덱스로 ms 단위라 한 스레드로 충분하다.
 * 대가는 느린 쿼리 하나가 뒤의 푸시를 모두 늦추는 것이다. 그만큼 몰리게 되면 사용자 id로 나눈 여러 단일 스레드로 바꾼다.
 * 알림 수는 다른 앱을 HTTP로 불러 세므로 이 스레드에서 세지 않는다(PushSubscriber).
 *
 * 시작할 때 Redis에 못 붙으면 컨테이너는 예외를 던져 앱을 죽인다(재시도는 한 번 붙은 뒤 끊겼을 때만 한다).
 * 푸시는 부가 기능이라 Redis가 없어도 서버는 떠야 하므로, 실패하면 경고만 남기고 붙을 때까지 주기적으로 다시 시작한다.
 */
@Slf4j
class PushListenerContainer extends RedisMessageListenerContainer {

    private final ExecutorService messageExecutor = Executors.newSingleThreadExecutor(
            runnable -> new Thread(runnable, "push-subscriber"));

    private final ScheduledExecutorService retryExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "push-subscribe-retry");
        thread.setDaemon(true);
        return thread;
    });

    PushListenerContainer(RedisConnectionFactory connectionFactory, PushSubscriber subscriber) {
        setConnectionFactory(connectionFactory);
        // Executor 빈으로 만들면 Boot의 기본 작업 실행기가 물러나므로, 컨테이너가 닫힐 때 같이 끄는 방식으로 쥔다
        setTaskExecutor(new TaskExecutorAdapter(messageExecutor));
        // 구독 대기는 스레드 하나를 계속 붙잡는다. 따로 지정하지 않으면 위 실행기를 같이 써서 푸시 처리 스레드를 막아 버린다
        setSubscriptionExecutor(new SimpleAsyncTaskExecutor("push-subscription-"));
        addMessageListener(subscriber, new ChannelTopic(PushMessage.CHANNEL));
    }

    @Override
    public void start() {
        try {
            super.start();
        } catch (RuntimeException e) {
            log.warn("푸시 구독을 시작하지 못했다. {}ms 뒤 다시 시도한다: {}", DEFAULT_RECOVERY_INTERVAL, e.toString());
            stop();   // 시작된 것으로 남아 있으면 다시 start()를 불러도 아무 일도 하지 않는다
            if (!retryExecutor.isShutdown()) {
                retryExecutor.schedule(this::start, DEFAULT_RECOVERY_INTERVAL, TimeUnit.MILLISECONDS);
            }
        }
    }

    @Override
    public void destroy() throws Exception {
        retryExecutor.shutdownNow();
        super.destroy();
        messageExecutor.shutdownNow();
    }
}
