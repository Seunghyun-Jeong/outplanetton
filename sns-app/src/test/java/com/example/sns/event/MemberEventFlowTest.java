package com.example.sns.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.messages.member.MemberTopic;
import com.example.messages.notification.NotificationTopic;
import com.example.sns.dto.UserSignUpRequest;
import com.example.sns.entity.DmMember;
import com.example.sns.entity.User;
import com.example.sns.repository.ChatMessageRepository;
import com.example.sns.repository.ChatRoomRepository;
import com.example.sns.repository.DmMemberRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.ChatService;
import com.example.sns.service.UserService;
import com.example.sns.support.TestUsers;
import java.time.Duration;
import java.util.Map;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.annotation.DirtiesContext;

/**
 * UserService → Outbox → 릴레이 → Kafka → 소비자 → DM 회원 사본까지의 실제 경로.
 * 소비자를 켠 컨텍스트라 DB를 따로 쓰고 끝나면 버린다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:memberflow;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1",
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "spring.kafka.listener.auto-startup=true"
})
@EmbeddedKafka(topics = {MemberTopic.NAME, MemberTopic.DLT, NotificationTopic.NAME}, partitions = 3,
        brokerProperties = "auto.create.topics.enable=false")
@DirtiesContext
class MemberEventFlowTest {

    private static final Duration WAIT = Duration.ofSeconds(30);

    @Autowired private UserService userService;
    @Autowired private ChatService chatService;
    @Autowired private OutboxRelay relay;
    @Autowired private UserRepository userRepository;
    @Autowired private DmMemberRepository dmMemberRepository;
    @Autowired private ChatRoomRepository chatRoomRepository;
    @Autowired private ChatMessageRepository chatMessageRepository;
    @Autowired private KafkaTemplate<String, String> kafkaTemplate;
    @Autowired private EmbeddedKafkaBroker embeddedKafka;
    @Autowired private TestUsers testUsers;

    @Test
    @DisplayName("가입과 이름 변경이 사본에 반영되고, 탈퇴하면 사본이 비고 방과 메시지가 지워진다")
    void 회원_변경이_사본에_닿는다() {
        User friend = testUsers.create("friend");
        UserSignUpRequest request = new UserSignUpRequest();
        request.setUsername("joiner");
        request.setPassword("Test1234!");

        userService.signup(request);
        relay.relayPending();
        Long id = userRepository.findByUsername("joiner").orElseThrow().getId();
        await().atMost(WAIT).untilAsserted(() ->
                assertThat(dmMemberRepository.findById(id)).map(DmMember::getUsername).contains("joiner"));

        Long roomId = chatService.openRoom(friend.getId(), id);
        chatService.sendMessage(friend.getId(), roomId, "안녕");
        userService.updateUsername(id, "joiner2");
        relay.relayPending();
        await().atMost(WAIT).untilAsserted(() ->
                assertThat(dmMemberRepository.findById(id)).map(DmMember::getUsername).contains("joiner2"));

        userService.deleteUser("joiner2");
        relay.relayPending();
        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(dmMemberRepository.findById(id)).map(DmMember::isWithdrawn).contains(true);
            assertThat(chatRoomRepository.findById(roomId)).isEmpty();
            assertThat(chatMessageRepository.count()).isZero();
        });
    }

    @Test
    @DisplayName("읽을 수 없는 회원 이벤트는 같은 파티션 번호의 DLT로 간다")
    void 읽을_수_없으면_DLT() {
        kafkaTemplate.send(MemberTopic.NAME, 2, "7", "not json");

        var factory = new DefaultKafkaConsumerFactory<>(
                KafkaTestUtils.consumerProps("dlt-check", "false", embeddedKafka),
                new StringDeserializer(), new StringDeserializer());
        try (Consumer<String, String> consumer = factory.createConsumer()) {
            embeddedKafka.consumeFromAnEmbeddedTopic(consumer, MemberTopic.DLT);
            ConsumerRecord<String, String> dead = KafkaTestUtils.getSingleRecord(consumer, MemberTopic.DLT, WAIT);
            assertThat(Map.entry(dead.partition(), dead.value())).isEqualTo(Map.entry(2, "not json"));
        }
    }
}
