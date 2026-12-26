package com.example.sns.controller;

import com.example.sns.support.MySqlTestContainer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;

/** LikeConcurrencyTest를 MySQL에서 돌린다. 컨테이너는 컨텍스트가 JVM 끝까지 남으므로 멈추지 않는다(Testcontainers가 지운다) */
class LikeConcurrencyMySqlTest extends LikeConcurrencyTest {

    private static final GenericContainer<?> MYSQL = MySqlTestContainer.create("sns_like", "liketest", "like-test");

    @DynamicPropertySource
    static void mysql(DynamicPropertyRegistry registry) {
        MYSQL.start();
        registry.add("spring.datasource.url", () -> MySqlTestContainer.jdbcUrl(MYSQL, "sns_like"));
        registry.add("spring.datasource.username", () -> "liketest");
        registry.add("spring.datasource.password", () -> "like-test");
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
    }
}
