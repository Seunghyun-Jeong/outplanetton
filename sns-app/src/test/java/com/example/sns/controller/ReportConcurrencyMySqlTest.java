package com.example.sns.controller;

import com.example.messages.support.MySqlTestContainer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;

/** ReportConcurrencyTest를 MySQL에서 돌린다. 컨테이너는 컨텍스트가 JVM 끝까지 남으므로 멈추지 않는다(Testcontainers가 지운다) */
class ReportConcurrencyMySqlTest extends ReportConcurrencyTest {

    private static final GenericContainer<?> MYSQL = MySqlTestContainer.create("sns_report", "reporttest", "report-test");

    @DynamicPropertySource
    static void mysql(DynamicPropertyRegistry registry) {
        MySqlTestContainer.useAsDataSource(registry, MYSQL, "sns_report", "reporttest", "report-test");
    }
}
