package com.example.sns.support;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * 분리한 앱이 붙는 MySQL. MYSQL_USER로 만든 계정은 MYSQL_DATABASE 스키마에만 권한이 있어,
 * 그 앱에 남의 테이블을 읽는 코드가 있으면 분리 테스트에서 드러난다.
 */
public final class MySqlTestContainer {

    private static final int PORT = 3306;

    private MySqlTestContainer() {
    }

    public static GenericContainer<?> create(String database, String user, String password) {
        return new GenericContainer<>("mysql:8.4")
                .withEnv("MYSQL_ROOT_PASSWORD", "root-test")
                .withEnv("MYSQL_DATABASE", database)
                .withEnv("MYSQL_USER", user)
                .withEnv("MYSQL_PASSWORD", password)
                .withExposedPorts(PORT)
                // 초기화하는 동안 뜨는 임시 서버(port: 0)가 아니라 실제 서버가 뜰 때까지 기다린다
                .waitingFor(Wait.forLogMessage(".*ready for connections.*port: 3306 .*\\n", 1));
    }

    public static String jdbcUrl(GenericContainer<?> mysql, String database) {
        return "jdbc:mysql://" + mysql.getHost() + ":" + mysql.getMappedPort(PORT)
                + "/" + database + "?serverTimezone=UTC&characterEncoding=UTF-8";
    }
}
