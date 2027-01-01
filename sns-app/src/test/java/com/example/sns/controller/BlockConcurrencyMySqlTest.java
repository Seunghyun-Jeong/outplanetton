package com.example.sns.controller;

import com.example.messages.support.MySqlTestContainer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;

/** BlockConcurrencyTest를 MySQL에서 돌린다. 컨테이너를 멈추지 않는 이유는 FollowConcurrencyMySqlTest와 같다 */
class BlockConcurrencyMySqlTest extends BlockConcurrencyTest {

    private static final GenericContainer<?> MYSQL = MySqlTestContainer.create("sns_block", "blocktest", "block-test");

    @DynamicPropertySource
    static void mysql(DynamicPropertyRegistry registry) {
        MySqlTestContainer.useAsDataSource(registry, MYSQL, "sns_block", "blocktest", "block-test");
    }
}
