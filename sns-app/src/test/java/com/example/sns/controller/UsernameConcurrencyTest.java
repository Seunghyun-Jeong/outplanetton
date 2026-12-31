package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.example.messages.json.EventJson;
import com.example.messages.member.MemberEvent;
import com.example.messages.member.MemberTopic;
import com.example.sns.dto.UserSignUpRequest;
import com.example.sns.entity.User;
import com.example.sns.repository.OutboxRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.UserService;
import com.example.sns.support.ConcurrentRequests;
import com.example.sns.support.TestUsers;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 같은 아이디를 동시에 가져가려는 가입, 닉네임 변경이 한 건만 성공하고
 * 나머지는 순서대로 보냈을 때와 같은 중복 응답을 받는지 확인한다.
 *
 * HTTP로 보내고 트랜잭션으로 감싸지 않는 이유는 LikeConcurrencyTest와 같다.
 * 유니크 제약 위반은 DB마다 다르게 올라와 UsernameConcurrencyMySqlTest가 같은 테스트를 MySQL에서 한 번 더 돌린다.
 */
@SpringBootTest
@AutoConfigureMockMvc
class UsernameConcurrencyTest {

    private static final int THREADS = 8;
    /** 한 번으로는 겹치지 않고 지나갈 수 있어 반복한다 */
    private static final int ROUNDS = 10;
    private static final String NAME = "uc_same";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private EventJson eventJson;

    @Autowired
    private TestUsers testUsers;

    private final List<User> members = new ArrayList<>();

    @BeforeEach
    void setUp() {
        outboxRepository.deleteAllInBatch();
    }

    @AfterEach
    void tearDown() {
        clear();
    }

    @Test
    @DisplayName("같은 아이디로 동시에 가입하면 한 명만 가입되고 나머지는 중복 아이디 응답이다")
    void 가입_동시_요청() throws Exception {
        for (int i = 0; i < ROUNDS; i++) {
            clear();

            Map<String, Long> responses = ConcurrentRequests.send(mockMvc, THREADS, n -> signUp());

            MockHttpServletResponse duplicate = mockMvc.perform(signUp()).andReturn().getResponse();
            assertThat(duplicate.getStatus()).isEqualTo(400);
            assertThat(responses).hasSize(2)
                    .containsEntry(duplicate.getStatus() + " " + ConcurrentRequests.body(duplicate), THREADS - 1L)
                    .anySatisfy((response, count) -> {
                        assertThat(response).startsWith("200 ");
                        assertThat(count).isEqualTo(1);
                    });
            User saved = userRepository.findByUsername(NAME).orElseThrow();
            // 실패한 쪽의 이벤트가 남으면 드러나도록 회원 이벤트 전부를 본다
            assertThat(memberEvents()).extracting(MemberEvent::memberId, MemberEvent::username)
                    .containsExactly(tuple(saved.getId(), NAME));
        }
    }

    @Test
    @DisplayName("여러 회원이 같은 닉네임으로 동시에 변경하면 한 명만 바뀌고 나머지는 중복 닉네임 응답이다")
    void 닉네임_변경_동시_요청() throws Exception {
        for (int i = 0; i < ROUNDS; i++) {
            clear();
            IntStream.range(0, THREADS).forEach(n -> members.add(testUsers.create("uc_" + n)));
            User late = testUsers.create("uc_late");
            members.add(late);

            Map<String, Long> responses = ConcurrentRequests.send(mockMvc, THREADS, n -> rename(members.get(n)));

            MockHttpServletResponse duplicate = mockMvc.perform(rename(late)).andReturn().getResponse();
            assertThat(duplicate.getStatus()).isEqualTo(400);
            assertThat(ConcurrentRequests.body(duplicate)).isEqualTo("{\"message\":\"이미 사용 중인 닉네임입니다.\"}");
            assertThat(responses).hasSize(2)
                    .containsEntry(duplicate.getStatus() + " " + ConcurrentRequests.body(duplicate), THREADS - 1L)
                    .anySatisfy((response, count) -> {
                        assertThat(response).startsWith("200 ");
                        assertThat(count).isEqualTo(1);
                    });
            User renamed = userRepository.findByUsername(NAME).orElseThrow();
            assertThat(memberEvents()).extracting(MemberEvent::memberId, MemberEvent::username)
                    .containsExactly(tuple(renamed.getId(), NAME));
        }
    }

    @Test
    @DisplayName("아이디 중복이 아닌 제약 위반은 중복 아이디 오류로 바꾸지 않는다")
    void 다른_제약_위반은_그대로() {
        // 요청 검증을 거치지 않고 불러 DB의 컬럼 길이(10)에 걸리게 한다
        UserSignUpRequest request = new UserSignUpRequest();
        request.setUsername("uc_toolong1");
        request.setPassword("Test1234!");

        assertThatThrownBy(() -> userService.signup(request)).isInstanceOf(DataIntegrityViolationException.class);
    }

    private void clear() {
        members.forEach(member -> userRepository.deleteById(member.getId()));
        members.clear();
        userRepository.findByUsername(NAME).ifPresent(user -> userRepository.deleteById(user.getId()));
        outboxRepository.deleteAllInBatch();
    }

    private MockHttpServletRequestBuilder signUp() {
        return post("/api/users/signup").param("username", NAME).param("password", "Test1234!");
    }

    private MockHttpServletRequestBuilder rename(User member) {
        return put("/api/users/username").cookie(testUsers.cookie(member))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + NAME + "\"}");
    }

    private List<MemberEvent> memberEvents() {
        return outboxRepository.findAll().stream()
                .filter(row -> MemberTopic.NAME.equals(row.getTopic()))
                .map(row -> eventJson.read(row.getPayload(), MemberEvent.class))
                .toList();
    }
}
