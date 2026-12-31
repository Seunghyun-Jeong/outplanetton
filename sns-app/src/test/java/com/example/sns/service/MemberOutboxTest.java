package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.example.messages.json.EventJson;
import com.example.messages.member.MemberEvent;
import com.example.messages.member.MemberTopic;
import com.example.sns.advice.GlobalExceptionHandler;
import com.example.sns.dto.UserSignUpRequest;
import com.example.sns.entity.Outbox;
import com.example.sns.entity.User;
import com.example.sns.repository.OutboxRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.support.TestWithdrawals;
import com.example.sns.support.TestUsers;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * UserService의 회원 변경이 회원 상태 전체와 증가한 버전을 Outbox에 적는지 확인한다.
 * 커밋과 롤백을 봐야 해서 @Transactional을 붙이지 않고, 만든 회원은 끝나고 지운다.
 */
@SpringBootTest
class MemberOutboxTest {

    @Autowired
    private TestWithdrawals testWithdrawals;

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private EventJson eventJson;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private TestUsers testUsers;

    @MockitoBean
    private FileStorageService fileStorageService;

    @BeforeEach
    @AfterEach
    void clean() {
        outboxRepository.deleteAllInBatch();
        List.of("mo_join", "mo_new", "mo_lock", "mo_locked").forEach(name ->
                userRepository.findByUsername(name).ifPresent(user -> userRepository.deleteById(user.getId())));
    }

    @Test
    @DisplayName("가입, 이름, 사진, 정지, 해제, 탈퇴 요청, 삭제가 회원 id를 키로, 상태 전체와 증가한 버전을 담아 저장된다")
    void 회원_변경이_적힌다() {
        userService.signup(signUp("mo_join"));
        Long id = userRepository.findByUsername("mo_join").orElseThrow().getId();
        userService.updateUsername(id, "mo_new");
        org.mockito.Mockito.when(fileStorageService.storeProfileImage(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn("/uploads/p.png");
        userService.updateProfileImage(id, new MockMultipartFile("profileImage", new byte[]{1}));
        userService.suspendUser(id, "1d");
        userService.unsuspendUser(id);
        testWithdrawals.withdrawAndPurge(userRepository.findById(id).orElseThrow());

        List<Outbox> rows = outboxRepository.findAll().stream()
                .filter(row -> row.getTopic().equals(MemberTopic.NAME))
                .toList();
        assertThat(rows).extracting(Outbox::getMessageKey).containsOnly(id);
        List<MemberEvent> events = rows.stream().map(row -> eventJson.read(row.getPayload(), MemberEvent.class)).toList();
        assertThat(events).extracting(MemberEvent::memberId).containsOnly(id);
        assertThat(events).extracting(MemberEvent::version).containsExactly(0L, 1L, 2L, 3L, 4L, 5L, 5L);
        assertThat(events).extracting(MemberEvent::username)
                .containsExactly("mo_join", "mo_new", "mo_new", "mo_new", "mo_new", "mo_new", null);
        assertThat(events).extracting(MemberEvent::profileImageUrl)
                .containsExactly(null, null, "/uploads/p.png", "/uploads/p.png", "/uploads/p.png", "/uploads/p.png", null);
        assertThat(events).extracting(event -> event.suspendedUntil() != null)
                .containsExactly(false, false, false, true, false, false, false);
        assertThat(events).extracting(MemberEvent::withdrawn)
                .containsExactly(false, false, false, false, false, false, true);
        assertThat(events).extracting(MemberEvent::withdrawalPending)
                .containsExactly(false, false, false, false, false, true, false);
    }

    @Test
    @DisplayName("롤백되면 회원 이벤트도 남지 않는다")
    void 롤백되면_남지_않는다() {
        User user = testUsers.create("mo_join");

        transactionTemplate.executeWithoutResult(status -> {
            userService.signup(signUp("mo_new"));
            userService.suspendUser(user.getId(), "1d");
            status.setRollbackOnly();
        });

        assertThat(outboxRepository.findAll()).isEmpty();
        assertThat(userRepository.findByUsername("mo_new")).isEmpty();
    }

    @Test
    @DisplayName("닉네임 변경과 정지가 겹치면 늦게 저장하는 쪽이 409가 되고 정지는 풀리지 않는다")
    void 겹친_변경은_충돌() {
        User user = testUsers.create("mo_lock");

        OptimisticLockingFailureException conflict = catchThrowableOfType(OptimisticLockingFailureException.class,
                () -> transactionTemplate.executeWithoutResult(status -> {
                    userRepository.findById(user.getId()).orElseThrow();   // 정지 전의 값을 읽어 둔다
                    CompletableFuture.runAsync(() -> userService.suspendUser(user.getId(), "1d")).join();
                    userService.updateUsername(user.getId(), "mo_locked");
                }));

        assertThat(conflict).isNotNull();
        assertThat(userRepository.findById(user.getId()).orElseThrow()).satisfies(saved -> {
            assertThat(saved.isSuspended()).isTrue();
            assertThat(saved.getUsername()).isEqualTo("mo_lock");
        });
        assertThat(new GlobalExceptionHandler().handleConflict(conflict).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    private static UserSignUpRequest signUp(String username) {
        UserSignUpRequest request = new UserSignUpRequest();
        request.setUsername(username);
        request.setPassword("Test1234!");
        return request;
    }
}
