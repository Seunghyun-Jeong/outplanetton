package com.example.sns.support;

import java.time.Duration;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * S3 호환 저장소 컨테이너. JVM당 한 번만 띄우는 것은 RedisTestContainer와 같지만,
 * 띄우는 데 몇 초 걸려서 저장소가 필요한 테스트만 @ContextConfiguration(initializers = ...)로 붙인다.
 */
public class S3TestContainer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    /** docker-compose.yml의 s3와 같은 이미지. 한쪽을 올리면 다른 쪽도 올린다 */
    public static final String IMAGE = "chrislusf/seaweedfs:4.59";

    private static final int PORT = 8333;

    private static final GenericContainer<?> S3 = new GenericContainer<>(DockerImageName.parse(IMAGE))
            .withCommand("mini", "-dir=/data", "-webdav=false")
            .withEnv("AWS_ACCESS_KEY_ID", "sns-test")
            .withEnv("AWS_SECRET_ACCESS_KEY", "sns-test-secret")
            .withEnv("S3_BUCKET", "sns-uploads")
            .withExposedPorts(PORT)
            .waitingFor(Wait.forHttp("/healthz").forPort(PORT).withStartupTimeout(Duration.ofSeconds(60)));

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        synchronized (S3) {
            if (!S3.isRunning()) {
                S3.start();
            }
        }
        // 키와 버킷은 테스트 application.properties와 같다
        TestPropertyValues.of("storage.s3.endpoint=http://" + S3.getHost() + ":" + S3.getMappedPort(PORT))
                .applyTo(context);
    }
}
