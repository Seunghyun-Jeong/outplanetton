package com.example.sns.controller;

import com.example.messages.support.MySqlTestContainer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;

/** LoginAttemptLimitTest를 MySQL에서 돌린다. H2와 달리 기본 collation이 대소문자와 악센트를 구분하지 않고 조회한다 */
class LoginAttemptLimitMySqlTest extends LoginAttemptLimitTest {

    private static final GenericContainer<?> MYSQL = MySqlTestContainer.create("sns_login", "logintest", "login-test");

    @DynamicPropertySource
    static void mysql(DynamicPropertyRegistry registry) {
        MySqlTestContainer.useAsDataSource(registry, MYSQL, "sns_login", "logintest", "login-test");
    }
}
