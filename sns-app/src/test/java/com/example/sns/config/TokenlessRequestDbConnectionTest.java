package com.example.sns.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * 토큰이 없는 요청은 DB 커넥션을 얻지 않아야 한다.
 * 하나뿐인 커넥션을 테스트가 잡고 있으면 앱에서는 DB가 멈춘 것처럼 커넥션 획득이 타임아웃으로 실패한다.
 */
@AutoConfigureObservability
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "management.server.port=0",
                // liveness 경로는 쿠버네티스에서만 자동으로 켜진다
                "management.endpoint.health.probes.enabled=true",
                "spring.datasource.hikari.maximum-pool-size=1",
                "spring.datasource.hikari.connection-timeout=250"
        })
class TokenlessRequestDbConnectionTest {

    private static final String PROTECTED_API = "/api/posts/bookmarks";

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private MeterRegistry meterRegistry;

    @LocalManagementPort
    private int managementPort;

    @Value("${local.server.port}")
    private int serverPort;

    private Connection held;

    private double timeoutsBefore;

    @BeforeEach
    void holdOnlyConnection() throws SQLException {
        held = dataSource.getConnection();
        timeoutsBefore = connectionTimeouts();
    }

    @AfterEach
    void releaseConnection() throws SQLException {
        held.close();
    }

    @Test
    @DisplayName("쿠키 없는 공개 요청은 DB 커넥션 없이 필터를 통과한다")
    void 쿠키_없는_공개_요청() {
        assertNoConnectionNeeded(get(serverPort, "/api/users/signup-rules", new HttpHeaders()), HttpStatus.OK);
    }

    @Test
    @DisplayName("쿠키 없는 API 요청은 DB 커넥션 없이 401을 받는다")
    void 쿠키_없는_API_요청() {
        assertNoConnectionNeeded(get(serverPort, PROTECTED_API, new HttpHeaders()), HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("리프레시 쿠키 값이 비어 있어도 DB 커넥션 없이 401을 받는다")
    void 빈_리프레시_쿠키() {
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, AuthTokenIssuer.REFRESH_COOKIE + "=");

        assertNoConnectionNeeded(get(serverPort, PROTECTED_API, headers), HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("쿠키 없는 로그아웃은 DB 커넥션 없이 200을 받는다")
    void 쿠키_없는_로그아웃() {
        ResponseEntity<String> response = rest.postForEntity(url(serverPort, "/api/users/logout"), null, String.class);

        assertNoConnectionNeeded(response, HttpStatus.OK);
    }

    @Test
    @DisplayName("DB가 멈춰도 관리 포트의 메트릭은 200이다")
    void 관리_포트_메트릭() {
        assertNoConnectionNeeded(get(managementPort, "/actuator/prometheus", new HttpHeaders()), HttpStatus.OK);
    }

    @Test
    @DisplayName("DB가 멈춰도 liveness는 200이다")
    void 관리_포트_liveness() {
        assertNoConnectionNeeded(get(managementPort, "/actuator/health/liveness", new HttpHeaders()), HttpStatus.OK);
    }

    private ResponseEntity<String> get(int port, String path, HttpHeaders headers) {
        return rest.exchange(url(port, path), HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    private String url(int port, String path) {
        return "http://localhost:" + port + path;
    }

    // 상태 코드만 보면 커넥션 획득 실패를 코드가 삼킨 경우를 놓친다
    private void assertNoConnectionNeeded(ResponseEntity<String> response, HttpStatus expected) {
        assertThat(response.getStatusCode()).isEqualTo(expected);
        assertThat(connectionTimeouts()).isEqualTo(timeoutsBefore);
    }

    private double connectionTimeouts() {
        return meterRegistry.get("hikaricp.connections.timeout").counter().count();
    }
}
