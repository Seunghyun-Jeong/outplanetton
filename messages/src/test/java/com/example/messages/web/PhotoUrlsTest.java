package com.example.messages.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PhotoUrlsTest {

    // 앱처럼 없는 ${...}에서 시작이 실패하려면 Boot의 자동 설정이 있어야 한다. 없으면 ${...}가 문자열 그대로 주입된다
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PropertyPlaceholderAutoConfiguration.class))
            .withBean(PhotoUrls.class);

    @Test
    @DisplayName("저장한 경로 앞에 photo.base-url을 붙이고, 사진이 없으면 null")
    void 사진_호스트를_붙인다() {
        runner.withPropertyValues("photo.base-url=http://img.test").run(context -> {
            PhotoUrls photoUrls = context.getBean(PhotoUrls.class);

            assertThat(photoUrls.of("/uploads/a.png")).isEqualTo("http://img.test/uploads/a.png");
            assertThat(photoUrls.of(null)).isNull();
            assertThat(photoUrls.of("")).isNull();
        });
    }

    @Test
    @DisplayName("photo.base-url이 없거나 비어 있으면 시작하지 못한다")
    void 설정이_없으면_시작_실패() {
        runner.run(context -> assertThat(context).getFailure().hasStackTraceContaining("photo.base-url"));
        runner.withPropertyValues("photo.base-url=")
                .run(context -> assertThat(context).getFailure().hasStackTraceContaining("photo.base-url"));
    }
}
