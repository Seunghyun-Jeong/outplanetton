package com.example.sns;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.messages.support.MySqlTestContainer;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.MountableFile;

/**
 * scripts/dedupe-likes.sql을 유니크 제약이 없던 때의 테이블에 실행한다. 운영에서 쓰는 방법 그대로 mysql 클라이언트로 돌린다.
 */
class DedupeLikesScriptTest {

    private static final String DATABASE = "sns_old";

    @Test
    @DisplayName("중복 좋아요는 id가 가장 작은 행만 남고 유니크 제약이 생기며, 다시 실행해도 된다")
    void 중복을_지우고_제약을_추가한다() throws Exception {
        try (GenericContainer<?> mysql = MySqlTestContainer.create(DATABASE, "dedupe", "dedupe-test")) {
            mysql.start();
            query(mysql, """
                    CREATE TABLE post_like (id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT, post_id BIGINT,
                        liked_at DATETIME(6));
                    CREATE TABLE comment_like (id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT, comment_id BIGINT,
                        liked_at DATETIME(6));
                    INSERT INTO post_like (id, user_id, post_id) VALUES (1, 1, 1), (2, 1, 1), (3, 1, 2), (4, 2, 1), (5, 1, 1);
                    INSERT INTO comment_like (id, user_id, comment_id) VALUES (1, 1, 1), (2, 2, 1), (3, 2, 1), (4, 1, 2);
                    """);
            mysql.copyFileToContainer(MountableFile.forHostPath("../scripts/dedupe-likes.sql"), "/tmp/dedupe.sql");

            assertThat(run(mysql)).contains("duplicated_post_likes\n1\n", "duplicated_comment_likes\n1\n");
            assertThat(run(mysql)).contains("duplicated_post_likes\n0\n", "duplicated_comment_likes\n0\n");

            assertThat(query(mysql, "SELECT id FROM post_like ORDER BY id")).isEqualTo("id\n1\n3\n4\n");
            assertThat(query(mysql, "SELECT id FROM comment_like ORDER BY id")).isEqualTo("id\n1\n2\n4\n");
            assertThat(query(mysql, """
                    SELECT CONSTRAINT_NAME FROM information_schema.TABLE_CONSTRAINTS
                    WHERE CONSTRAINT_SCHEMA = DATABASE() AND CONSTRAINT_TYPE = 'UNIQUE' ORDER BY CONSTRAINT_NAME
                    """).lines().skip(1).toList())
                    .isEqualTo(List.of("uk_comment_like_user_comment", "uk_post_like_user_post"));
        }
    }

    private String run(GenericContainer<?> mysql) throws IOException, InterruptedException {
        return exec(mysql, "mysql -udedupe " + DATABASE + " < /tmp/dedupe.sql");
    }

    private String query(GenericContainer<?> mysql, String sql) throws IOException, InterruptedException {
        return exec(mysql, "mysql -udedupe " + DATABASE + " -e \"" + sql + "\"");
    }

    private String exec(GenericContainer<?> mysql, String command) throws IOException, InterruptedException {
        ExecResult result = mysql.execInContainer("sh", "-c", "MYSQL_PWD=dedupe-test " + command);
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        return result.getStdout();
    }
}
