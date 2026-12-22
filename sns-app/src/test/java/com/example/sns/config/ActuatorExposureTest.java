package com.example.sns.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * 메트릭은 관리 포트로만 연다. 본 포트로 열려 있으면 서비스 주소로 들어온 누구나 내부 수치를 본다.
 * 관리 포트에는 로그인 쿠키가 없는 Prometheus가 긁으러 오므로 인증 없이 열려야 한다.
 */
@AutoConfigureObservability
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.server.port=0")
class ActuatorExposureTest {

    @Autowired
    private TestRestTemplate rest;

    @LocalManagementPort
    private int managementPort;

    @Value("${local.server.port}")
    private int serverPort;

    @Test
    @DisplayName("본 포트에서는 /actuator/prometheus가 열리지 않는다")
    void 본_포트에서는_막혀_있다() {
        ResponseEntity<String> response = rest.getForEntity("http://localhost:" + serverPort + "/actuator/prometheus", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("관리 포트에서는 로그인 없이 /actuator/prometheus를 읽고 알림 지연 지표가 들어 있다")
    void 관리_포트에서는_인증_없이_열려_있다() {
        ResponseEntity<String> response = rest.getForEntity("http://localhost:" + managementPort + "/actuator/prometheus", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("notification_delivery_latency_seconds_bucket");
    }

    @Test
    @DisplayName("관리 포트에서도 health와 prometheus 외에는 열지 않는다")
    void 관리_포트에는_두_개만_노출한다() {
        ResponseEntity<String> response = rest.getForEntity("http://localhost:" + managementPort + "/actuator/env", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
