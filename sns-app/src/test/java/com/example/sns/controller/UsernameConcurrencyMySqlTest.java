package com.example.sns.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.example.messages.support.ConcurrentRequests;
import com.example.messages.support.MySqlTestContainer;
import com.example.sns.entity.User;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;

/**
 * UsernameConcurrencyTest를 MySQL에서 돌린다. 컨테이너를 멈추지 않는 이유는 FollowConcurrencyMySqlTest와 같다.
 *
 * 방금 비워진 이름을 가져가는 경우는 MySQL에서만 확인한다. 유니크 인덱스에서 지운 레코드가 purge 전까지 남아,
 * 동시에 저장하면 데드락이 난다.
 */
class UsernameConcurrencyMySqlTest extends UsernameConcurrencyTest {

    /** 데드락은 매번 나지 않아 반복한다 */
    private static final int PURGE_ROUNDS = 50;

    private static final GenericContainer<?> MYSQL = MySqlTestContainer.create("sns_name", "nametest", "name-test");

    @DynamicPropertySource
    static void mysql(DynamicPropertyRegistry registry) {
        MySqlTestContainer.useAsDataSource(registry, MYSQL, "sns_name", "nametest", "name-test");
    }

    @MockitoSpyBean
    private PasswordEncoder passwordEncoder;

    @Test
    @DisplayName("방금 비워진 닉네임으로 여러 회원이 동시에 변경해도 한 명만 바뀌고 나머지는 중복 닉네임 응답이다")
    void 비워진_닉네임_변경_동시_요청() throws Exception {
        for (int i = 0; i < PURGE_ROUNDS; i++) {
            clear();
            IntStream.range(0, THREADS).forEach(n -> members.add(testUsers.create("uc_" + n)));
            User late = testUsers.create("uc_late");
            members.add(late);

            try (Connection snapshot = blockPurge()) {
                freeName();

                Map<String, Long> responses = ConcurrentRequests.send(mockMvc, THREADS, n -> rename(members.get(n)));

                assertDuplicateNickname(assertOnlyOneSaved(responses, rename(late)));
            }
        }
    }

    @Test
    @DisplayName("방금 비워진 아이디로 동시에 가입해도 한 명만 가입되고 나머지는 중복 아이디 응답이다")
    void 비워진_아이디_가입_동시_요청() throws Exception {
        // 해시 시간이 제각각이면 INSERT가 겹치지 않아, 해시가 모두 끝난 뒤 함께 저장하게 한다
        CyclicBarrier hashed = new CyclicBarrier(THREADS);
        doAnswer(invocation -> {
            Object hash = invocation.callRealMethod();
            hashed.await(10, TimeUnit.SECONDS);
            return hash;
        }).when(passwordEncoder).encode(any());

        for (int i = 0; i < PURGE_ROUNDS; i++) {
            clear();

            try (Connection snapshot = blockPurge()) {
                freeName();

                Map<String, Long> responses = ConcurrentRequests.send(mockMvc, THREADS, n -> signUp());

                assertOnlyOneSaved(responses, signUp());
            }
        }
    }

    /** 먼저 연 스냅숏이 살아 있으면 그 뒤에 지운 인덱스 레코드는 purge되지 않는다 */
    private Connection blockPurge() throws SQLException {
        Connection connection = DriverManager.getConnection(
                MySqlTestContainer.jdbcUrl(MYSQL, "sns_name"), "nametest", "name-test");
        try (Statement statement = connection.createStatement()) {
            statement.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT");
        }
        return connection;
    }

    private void freeName() {
        User holder = testUsers.create(NAME);
        members.add(holder);
        userService.updateUsername(holder.getId(), "uc_old");
        outboxRepository.deleteAllInBatch();
    }
}
