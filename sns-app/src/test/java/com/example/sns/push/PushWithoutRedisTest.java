package com.example.sns.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;

import com.example.messages.push.PushPublisher;
import com.example.sns.SnsApplication;
import com.example.sns.entity.User;
import com.example.sns.service.UserService;
import com.example.sns.support.TestUsers;
import com.example.sns.support.RedisTestContainer;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.FixedHostPortGenericContainer;

/**
 * 푸시는 부가 기능이라 Redis가 없어도 서버는 떠야 한다. 뜬 뒤 Redis가 생기면 구독이 붙는다.
 * 공용 Redis 컨테이너(RedisTestContainer)와 따로, 이 테스트가 정한 주소로 띄운다.
 */
class PushWithoutRedisTest {

    private ConfigurableApplicationContext server;
    private FixedHostPortGenericContainer<?> lateRedis;

    @AfterEach
    void stop() {
        if (server != null) {
            server.close();
        }
        if (lateRedis != null) {
            lateRedis.stop();
        }
    }

    @Test
    @DisplayName("Redis가 없어도 서버가 뜨고, 비밀번호 변경은 성공하며, 발행은 예외 없이 실패로 집계되고, Redis가 생기면 구독된다")
    void Redis가_없어도_뜨고_생기면_구독한다() throws IOException {
        int port = freePort();
        server = new SpringApplicationBuilder(SnsApplication.class)
                // 공용 컨테이너 주소를 넣는 이니셜라이저(RedisTestContainer)보다 나중에 돌아 같은 키를 덮어쓴다
                .initializers(context -> TestPropertyValues.of("spring.data.redis.port=" + port).applyTo(context))
                .run("--spring.datasource.url=jdbc:h2:mem:withoutredis;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1",
                        "--server.port=0", "--management.server.port=-1");
        MeterRegistry registry = server.getBean(MeterRegistry.class);

        assertThat(server.isActive()).isTrue();
        assertThat(registry.get("push.subscribed").gauge().value()).isZero();
        assertThatCode(() -> server.getBean(PushPublisher.class).chatBadge(1L)).doesNotThrowAnyException();
        assertThat(registry.get("push.publish").tag("result", "failed").counter().count()).isEqualTo(1);

        // 소켓 닫기 발행이 실패해도 비밀번호 변경은 끝난다
        User user = server.getBean(TestUsers.class).create("noredis");
        User changed = server.getBean(UserService.class)
                .changePassword(user.getId(), user.getPassword(), "Newpass12!");
        assertThat(changed.getTokenVersion()).isEqualTo(1);
        assertThat(registry.get("push.publish").tag("result", "failed").counter().count()).isEqualTo(2);

        lateRedis = new FixedHostPortGenericContainer<>(RedisTestContainer.IMAGE).withFixedExposedPort(port, 6379);
        lateRedis.start();

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(registry.get("push.subscribed").gauge().value()).isEqualTo(1));
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
