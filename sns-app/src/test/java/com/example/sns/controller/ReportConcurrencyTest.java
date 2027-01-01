package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.messages.support.ConcurrentRequests;
import com.example.sns.entity.Report;
import com.example.sns.entity.User;
import com.example.sns.repository.ReportRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.ReportService;
import com.example.sns.support.TestUsers;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 같은 신고가 동시에 와도 대기 신고가 한 건만 남는지 확인한다.
 *
 * HTTP로 보내고 트랜잭션으로 감싸지 않는 이유는 LikeConcurrencyTest와 같다.
 * H2와 MySQL은 잠금 동작이 달라 ReportConcurrencyMySqlTest가 같은 테스트를 MySQL에서 한 번 더 돌린다.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ReportConcurrencyTest {

    private static final int THREADS = 8;
    /** 한 번으로는 겹치지 않고 지나갈 수 있어 반복한다 */
    private static final int ROUNDS = 20;

    private static final String ACCEPTED = "200 신고가 접수되었습니다.";
    private static final String DUPLICATED = "400 이미 신고한 유저입니다. 처리될 때까지 기다려주세요.";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ReportRepository reportRepository;

    @Autowired
    private ReportService reportService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TestUsers testUsers;

    private User me;
    private User other;

    @BeforeEach
    void setUp() {
        me = testUsers.create("rcme");
        other = testUsers.create("rcother");
    }

    @AfterEach
    void tearDown() {
        reportRepository.deleteAllInBatch();
        userRepository.delete(me);
        userRepository.delete(other);
    }

    @Test
    @DisplayName("같은 대상을 동시에 여러 번 신고하면 한 건만 접수되고 나머지는 이미 신고한 유저라는 400을 받는다")
    void 신고_동시_요청() throws Exception {
        List<Round> rounds = new ArrayList<>();
        for (int i = 0; i < ROUNDS; i++) {
            reportRepository.deleteAllInBatch();
            Map<String, Long> responses = send(n -> report(me, other));
            rounds.add(new Round(responses, pending()));
        }

        assertThat(rounds).containsOnly(new Round(
                Map.of(ACCEPTED, 1L, DUPLICATED, (long) THREADS - 1), 1));
    }

    @Test
    @DisplayName("처리가 끝난 뒤에는 다시 신고할 수 있고, 그때 동시에 신고해도 대기 신고는 한 건이다")
    void 처리된_뒤_동시_재신고() throws Exception {
        List<Round> rounds = new ArrayList<>();
        for (int i = 0; i < ROUNDS; i++) {
            Map<String, Long> responses = send(n -> report(me, other));
            rounds.add(new Round(responses, pending()));
            reportService.rejectAll(other.getId());
        }

        assertThat(rounds).containsOnly(new Round(
                Map.of(ACCEPTED, 1L, DUPLICATED, (long) THREADS - 1), 1));
        assertThat(reportRepository.countByStatus(Report.Status.REJECTED)).isEqualTo(ROUNDS);
    }

    @Test
    @DisplayName("두 사람이 서로 동시에 신고해도 각자 한 건씩만 접수된다")
    void 서로_신고_동시_요청() throws Exception {
        List<Round> rounds = new ArrayList<>();
        for (int i = 0; i < ROUNDS; i++) {
            reportRepository.deleteAllInBatch();
            Map<String, Long> responses = send(n -> n % 2 == 0 ? report(me, other) : report(other, me));
            rounds.add(new Round(responses, pending()));
        }

        assertThat(rounds).containsOnly(new Round(
                Map.of(ACCEPTED, 2L, DUPLICATED, (long) THREADS - 2), 2));
    }

    private long pending() {
        return reportRepository.countByStatus(Report.Status.PENDING);
    }

    private MockHttpServletRequestBuilder report(User reporter, User target) {
        return post("/api/users/{id}/report", target.getId())
                .cookie(testUsers.cookie(reporter))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"SPAM\",\"detail\":\"\"}");
    }

    private Map<String, Long> send(IntFunction<MockHttpServletRequestBuilder> request) throws Exception {
        return ConcurrentRequests.send(mockMvc, THREADS, request, ReportConcurrencyTest::statusAndMessage);
    }

    private static String statusAndMessage(MockHttpServletResponse response) {
        return response.getStatus() + " " + JsonPath.<String>read(ConcurrentRequests.body(response), "$.message");
    }

    private record Round(Map<String, Long> responses, long pending) {
    }
}
