package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** DM을 앱으로 나누면 회원 테이블이 없다. DM 코드는 회원 사본(DmMember)만 읽어야 한다 */
class DmDependencyTest {

    // entity, repository 패키지 안에서는 import 없이 쓸 수 있어 주석을 뺀 본문 전체를 본다
    private static final Pattern COMMENT = Pattern.compile("/\\*.*?\\*/|//[^\n]*", Pattern.DOTALL);
    private static final Pattern MEMBER_TABLE = Pattern.compile("\\b(User|UserRepository|UserService)\\b");

    @Test
    @DisplayName("DM 소스는 User 엔티티, UserRepository, UserService를 쓰지 않는다")
    void DM_코드는_회원_테이블을_읽지_않는다() throws IOException {
        List<Path> sources;
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            sources = files.filter(path -> path.getFileName().toString().matches("(Chat|DmMember).*\\.java")).toList();
        }

        assertThat(sources).extracting(path -> path.getFileName().toString())
                .contains("ChatService.java", "DmMember.java", "DmMemberService.java");
        assertThat(sources).allSatisfy(path -> assertThat(MEMBER_TABLE.matcher(
                COMMENT.matcher(Files.readString(path)).replaceAll("")).find()).as(path.toString()).isFalse());
    }
}
