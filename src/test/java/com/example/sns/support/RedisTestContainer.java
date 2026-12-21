package com.example.sns.support;

import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 모든 Spring 테스트가 나눠 쓰는 Redis 컨테이너. META-INF/spring.factories에 등록돼 있어서
 * 테스트 클래스마다 붙이지 않아도 컨텍스트가 만들어질 때 주소가 속성으로 들어간다.
 *
 * JVM당 한 번만 띄운다. 컨텍스트가 캐시돼 여러 개 살아 있어도 같은 Redis의 같은 채널을 구독하는데,
 * 받는 사람의 세션이 없으면 아무 일도 하지 않으므로 서로 영향이 없다.
 * 컨테이너는 Testcontainers가 JVM이 끝날 때 지운다.
 */
public class RedisTestContainer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    /** docker-compose.yml의 redis와 같은 이미지. 한쪽을 올리면 다른 쪽도 올린다 */
    public static final String IMAGE = "redis:7.4-alpine";

    private static final int PORT = 6379;

    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse(IMAGE))
            .withExposedPorts(PORT);

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        synchronized (REDIS) {
            if (!REDIS.isRunning()) {
                REDIS.start();
            }
        }
        TestPropertyValues.of(
                "spring.data.redis.host=" + REDIS.getHost(),
                "spring.data.redis.port=" + REDIS.getMappedPort(PORT)
        ).applyTo(context);
    }
}
