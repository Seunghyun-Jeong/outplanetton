package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.messages.block.BlockEvent;
import com.example.messages.block.BlockTopic;
import com.example.messages.json.EventJson;
import com.example.messages.member.MemberEvent;
import com.example.messages.member.MemberTopic;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.Action;
import com.example.messages.notification.NotificationTopic;
import com.example.sns.entity.Outbox;
import com.example.sns.entity.User;
import com.example.sns.repository.OutboxRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.support.TestUsers;
import java.util.List;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 차단과 해제가 Outbox에 적는 이벤트. 커밋과 롤백을 봐야 해서 @Transactional을 붙이지 않고, 만든 데이터는 끝나고 지운다.
 */
@SpringBootTest
class BlockOutboxTest {

    @Autowired
    private UserBlockService userBlockService;

    @Autowired
    private UserService userService;

    @Autowired
    private FollowService followService;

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

    private User me;
    private User target;

    @BeforeEach
    void setUp() {
        clean();
        me = testUsers.create("bo_me");
        target = testUsers.create("bo_target");
    }

    @AfterEach
    void clean() {
        List.of("bo_me", "bo_target", "bo_renamed").forEach(name ->
                userRepository.findByUsername(name).ifPresent(user -> {
                    userBlockService.deleteAllOf(user.getId());
                    userRepository.deleteById(user.getId());
                }));
        outboxRepository.deleteAllInBatch();
    }

    @Test
    @DisplayName("차단하면 차단 이벤트 1건과 양쪽의 지난 알림 삭제 이벤트 2건이 적힌다")
    void 차단_이벤트() {
        userBlockService.block(me.getId(), target.getId());

        assertThat(rows(BlockTopic.NAME)).singleElement().satisfies(row -> {
            assertThat(row.getMessageKey()).isEqualTo(me.getId());
            BlockEvent event = eventJson.read(row.getPayload(), BlockEvent.class);
            assertThat(event.blockerId()).isEqualTo(me.getId());
            assertThat(event.blockedId()).isEqualTo(target.getId());
            assertThat(event.blocked()).isTrue();
            assertThat(event.version()).isEqualTo(version(me));
        });
        assertThat(rows(NotificationTopic.NAME)).allSatisfy(row ->
                        assertThat(row.getMessageKey()).isEqualTo(notification(row).recipientId()))
                .extracting(this::notification)
                .extracting(NotificationEvent::action, NotificationEvent::recipientId, NotificationEvent::actorId)
                .containsExactlyInAnyOrder(
                        Tuple.tuple(Action.ACTOR_BLOCKED, me.getId(), target.getId()),
                        Tuple.tuple(Action.ACTOR_BLOCKED, target.getId(), me.getId()));
        assertThat(rows(MemberTopic.NAME)).isEmpty();
    }

    @Test
    @DisplayName("이미 차단했거나 차단이 없던 해제는 이벤트도 버전 증가도 없다")
    void 바뀐_것이_없으면() {
        userBlockService.unblock(me.getId(), target.getId());
        assertThat(outboxRepository.findAll()).isEmpty();
        assertThat(version(me)).isZero();

        userBlockService.block(me.getId(), target.getId());
        outboxRepository.deleteAllInBatch();
        userBlockService.block(me.getId(), target.getId());

        assertThat(outboxRepository.findAll()).isEmpty();
        assertThat(version(me)).isEqualTo(1);
    }

    @Test
    @DisplayName("차단, 해제, 차단의 버전과 그 뒤 회원 이벤트의 버전이 계속 커진다")
    void 버전이_커진다() {
        userBlockService.block(me.getId(), target.getId());
        userBlockService.unblock(me.getId(), target.getId());
        userBlockService.block(me.getId(), target.getId());
        userService.updateUsername(me.getId(), "bo_renamed");

        assertThat(blockEvents()).extracting(BlockEvent::version, BlockEvent::blocked)
                .containsExactly(Tuple.tuple(1L, true), Tuple.tuple(2L, false), Tuple.tuple(3L, true));
        assertThat(rows(MemberTopic.NAME))
                .extracting(row -> eventJson.read(row.getPayload(), MemberEvent.class).version())
                .containsExactly(4L);
        // 해제는 알림 이벤트를 내지 않는다
        assertThat(rows(NotificationTopic.NAME)).hasSize(4);
    }

    @Test
    @DisplayName("회원을 이미 읽어 둔 트랜잭션에서도 올라간 버전을 담는다")
    void 이미_읽어_둔_회원() {
        transactionTemplate.executeWithoutResult(status -> {
            userRepository.findById(me.getId()).orElseThrow();
            userBlockService.block(me.getId(), target.getId());
            userBlockService.unblock(me.getId(), target.getId());
            userBlockService.block(me.getId(), target.getId());
        });

        assertThat(blockEvents()).extracting(BlockEvent::version).containsExactly(1L, 2L, 3L);
    }

    @Test
    @DisplayName("롤백되면 이벤트도 버전 증가도 없다")
    void 롤백() {
        transactionTemplate.executeWithoutResult(status -> {
            userBlockService.block(me.getId(), target.getId());
            status.setRollbackOnly();
        });

        assertThat(outboxRepository.findAll()).isEmpty();
        assertThat(version(me)).isZero();
    }

    @Test
    @DisplayName("팔로우한 사이를 차단하면 팔로우 알림 취소도 함께 적힌다")
    void 팔로우_취소와_함께() {
        followService.follow(me.getId(), target.getId());
        outboxRepository.deleteAllInBatch();

        userBlockService.block(me.getId(), target.getId());

        assertThat(rows(NotificationTopic.NAME)).extracting(row -> notification(row).action())
                .containsExactlyInAnyOrder(Action.CANCEL, Action.ACTOR_BLOCKED, Action.ACTOR_BLOCKED);
        assertThat(blockEvents()).hasSize(1);
    }

    private List<Outbox> rows(String topic) {
        return outboxRepository.findAll().stream().filter(row -> row.getTopic().equals(topic)).toList();
    }

    private List<BlockEvent> blockEvents() {
        return rows(BlockTopic.NAME).stream()
                .map(row -> eventJson.read(row.getPayload(), BlockEvent.class))
                .toList();
    }

    private NotificationEvent notification(Outbox row) {
        return eventJson.read(row.getPayload(), NotificationEvent.class);
    }

    private long version(User user) {
        return userRepository.findById(user.getId()).orElseThrow().getVersion();
    }
}
