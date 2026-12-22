package com.example.sns.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.apache5.Apache5HttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/** 사진 저장소(S3 호환) 클라이언트. 쓰는 곳은 FileStorageService 하나다 */
@Configuration
public class S3Config {

    /** Tomcat 기본 요청 스레드 수. 사진을 내보내는 동안 커넥션을 점유해서, 적으면 요청 스레드가 커넥션을 기다린다 */
    private static final int MAX_CONNECTIONS = 200;

    @Bean
    public S3Client s3Client(@Value("${storage.s3.endpoint}") URI endpoint,
                             @Value("${storage.s3.region}") String region,
                             @Value("${storage.s3.access-key}") String accessKey,
                             @Value("${storage.s3.secret-key}") String secretKey,
                             @Value("${storage.s3.connect-timeout}") Duration connectTimeout,
                             @Value("${storage.s3.socket-timeout}") Duration socketTimeout,
                             @Value("${storage.s3.attempt-timeout}") Duration attemptTimeout,
                             @Value("${storage.s3.call-timeout}") Duration callTimeout) {
        return S3Client.builder()
                .endpointOverride(endpoint)
                .region(Region.of(region))
                // 버킷 이름을 호스트 이름이 아니라 경로에 붙인다. 로컬 저장소는 버킷별 호스트 이름이 없다
                .forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)))
                // 기본값은 AWS에만 있는 체크섬을 항상 붙여서 S3 호환 저장소가 거절할 수 있다
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .httpClientBuilder(Apache5HttpClient.builder()
                        .maxConnections(MAX_CONNECTIONS)
                        .connectionTimeout(connectTimeout)
                        .socketTimeout(socketTimeout))
                // 저장소가 느려질 때 요청 스레드가 오래 붙잡히지 않게 재시도까지 합친 시간을 막는다
                .overrideConfiguration(c -> c.apiCallAttemptTimeout(attemptTimeout).apiCallTimeout(callTimeout))
                .build();
    }
}
