package com.example.sns.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.sns.SnsApplication;
import com.example.sns.entity.User;
import com.example.sns.support.S3TestContainer;
import com.example.sns.support.TestImages;
import com.example.sns.support.TestUsers;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/**
 * 서버 두 대(같은 JVM의 Spring 컨텍스트 두 개, 같은 DB, 같은 저장소)에서 한쪽에 올린 사진이 다른 쪽에서 열리는지 본다.
 * DB 이름을 따로 쓰는 이유는 push/MultiServerPushTest와 같다.
 */
class MultiServerUploadTest {

    private static final String DB_URL = "jdbc:h2:mem:multiserverupload;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1";

    private ConfigurableApplicationContext serverA;
    private ConfigurableApplicationContext serverB;

    @BeforeEach
    void startServers() {
        // 테이블은 A가 만들고 A가 마지막에 지운다
        serverA = start("create-drop");
        serverB = start("none");
    }

    @AfterEach
    void stopServers() {
        serverB.close();
        serverA.close();
    }

    private ConfigurableApplicationContext start(String ddlAuto) {
        return new SpringApplicationBuilder(SnsApplication.class)
                .initializers(new S3TestContainer())
                .run("--spring.datasource.url=" + DB_URL,
                        "--spring.jpa.hibernate.ddl-auto=" + ddlAuto,
                        "--server.port=0",
                        "--management.server.port=-1");
    }

    @Test
    @DisplayName("서버 A에 올린 사진이 서버 B에서 같은 내용과 형식으로 열린다")
    void 서버_A에_올린_사진이_서버_B에서_열린다() throws Exception {
        TestUsers users = serverA.getBean(TestUsers.class);
        User writer = users.create("uploader");
        Cookie cookie = users.cookie(writer);

        String created = client(serverA).post().uri("/api/posts")
                .header(HttpHeaders.COOKIE, cookie.getName() + "=" + cookie.getValue())
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(form())
                .retrieve().body(String.class);
        String imageUrl = new ObjectMapper().readTree(created).get("imageUrl").asText();

        ResponseEntity<byte[]> photo = download(serverB, imageUrl);

        assertThat(photo.getBody()).isEqualTo(download(serverA, imageUrl).getBody());
        assertThat(photo.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);
    }

    private static ResponseEntity<byte[]> download(ConfigurableApplicationContext server, String imageUrl) {
        return client(server).get().uri(URI.create(imageUrl).getPath()).retrieve().toEntity(byte[].class);
    }

    private static MultiValueMap<String, Object> form() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.IMAGE_PNG);
        ByteArrayResource file = new ByteArrayResource(TestImages.PNG) {
            @Override
            public String getFilename() {
                return "star.png";
            }
        };
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("content", "첫 별");
        form.add("image", new HttpEntity<>(file, headers));
        return form;
    }

    private static RestClient client(ConfigurableApplicationContext server) {
        return RestClient.create("http://127.0.0.1:" + server.getEnvironment().getProperty("local.server.port"));
    }
}
