package com.example.dm.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.dm.entity.DmMember;
import com.example.dm.repository.ChatMessageRepository;
import com.example.dm.repository.ChatRoomRepository;
import com.example.dm.repository.DmMemberRepository;
import com.example.dm.service.ChatService;
import com.example.dm.service.DmBlockService;
import com.example.dm.support.TestMembers;
import com.example.messages.block.BlockEvent;
import com.example.messages.block.BlockTopic;
import com.example.messages.json.EventJson;
import com.example.messages.logging.LogCapture;
import com.example.messages.member.MemberEvent;
import com.example.messages.member.MemberTopic;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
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
 * Kafka → 소비자 → DM 회원 사본과 차단 사본까지의 경로. 본 앱의 Outbox부터 이어지는 경로는 sns-app의 DmSplitTest가 확인한다.
 * 소비자를 켠 컨텍스트라 DB를 따로 쓰고 끝나면 버린다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:memberflow;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "spring.kafka.listener.auto-startup=true"
})
@EmbeddedKafka(topics = {MemberTopic.NAME, MemberTopic.DLT, BlockTopic.NAME, BlockTopic.DLT}, partitions = 3,
        brokerProperties = "auto.create.topics.enable=false")
@DirtiesContext
class MemberEventFlowTest {

    private static final Duration WAIT = Duration.ofSeconds(30);

    @Autowired private ChatService chatService;
    @Autowired private DmMemberRepository dmMemberRepository;
    @Autowired private ChatRoomRepository chatRoomRepository;
    @Autowired private ChatMessageRepository chatMessageRepository;
    @Autowired private KafkaTemplate<String, String> kafkaTemplate;
    @Autowired private EmbeddedKafkaBroker embeddedKafka;
    @Autowired private EventJson eventJson;
    @Autowired private TestMembers testMembers;
    @Autowired private DmBlockService dmBlockService;

    @Test
    @DisplayName("가입과 이름 변경이 사본에 반영되고, 탈퇴하면 사본이 비고 방과 메시지가 지워진다")
    void 회원_변경이_사본에_닿는다() {
        DmMember friend = testMembers.create("friend");
        Long id = friend.getId() + 1000;

        send(MemberEvent.of(id, 0, "joiner", null, null, 0, false));
        await().atMost(WAIT).untilAsserted(() ->
                assertThat(dmMemberRepository.findById(id)).map(DmMember::getUsername).contains("joiner"));

        Long roomId = chatService.openRoom(friend.getId(), id);
        chatService.sendMessage(friend.getId(), roomId, "안녕");
        send(MemberEvent.of(id, 1, "joiner2", null, null, 0, false));
        await().atMost(WAIT).untilAsserted(() ->
                assertThat(dmMemberRepository.findById(id)).map(DmMember::getUsername).contains("joiner2"));

        send(MemberEvent.withdrawn(id, 2));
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

    @Test
    @DisplayName("회원 이벤트의 결과 로그에 요청 ID가 붙고, 다음 이벤트에는 남지 않는다")
    void 결과_로그에_요청_ID() {
        MemberEvent joined = MemberEvent.of(5000L, 0, "traced", null, null, 0, false);
        // 같은 키라 같은 파티션, 같은 스레드에서 이어서 처리된다
        MemberEvent again = MemberEvent.of(5000L, 0, "traced", null, null, 0, false);
        ProducerRecord<String, String> record = new ProducerRecord<>(
                MemberTopic.NAME, "5000", eventJson.write(joined));
        record.headers().add("X-Request-Id", "a".repeat(32).getBytes(StandardCharsets.UTF_8));

        try (LogCapture logs = LogCapture.capture()) {
            kafkaTemplate.send(record);
            send(again);

            await().atMost(WAIT).untilAsserted(() -> assertThat(logs.containing(again.eventId())).isNotEmpty());
            assertThat(logs.containing(joined.eventId())).singleElement().satisfies(event -> {
                assertThat(LogCapture.requestId(event)).isEqualTo("a".repeat(32));
                assertThat(event.getFormattedMessage()).endsWith("결과=반영").doesNotContain("traced");
            });
            assertThat(logs.containing(again.eventId())).singleElement().satisfies(event -> {
                assertThat(LogCapture.requestId(event)).isNull();
                assertThat(event.getFormattedMessage()).contains("결과=넘김");
            });
        }
    }

    @Test
    @DisplayName("차단 이벤트를 받아 차단 사본에 반영하고, 결과 로그에 요청 ID가 붙는다")
    void 차단_이벤트() {
        BlockEvent event = BlockEvent.block(6000L, 6001L, 1);
        ProducerRecord<String, String> record = new ProducerRecord<>(BlockTopic.NAME, "6000", eventJson.write(event));
        record.headers().add("X-Request-Id", "b".repeat(32).getBytes(StandardCharsets.UTF_8));

        try (LogCapture logs = LogCapture.capture()) {
            kafkaTemplate.send(record);

            await().atMost(WAIT).untilAsserted(() -> {
                assertThat(dmBlockService.isBlocking(6000L, 6001L)).isTrue();
                assertThat(logs.containing(event.eventId())).singleElement()
                        .satisfies(log -> assertThat(LogCapture.requestId(log)).isEqualTo("b".repeat(32)));
            });
        }
    }

    @Test
    @DisplayName("읽을 수 없는 차단 이벤트는 차단 이벤트의 DLT로 간다")
    void 읽을_수_없는_차단_이벤트() {
        kafkaTemplate.send(BlockTopic.NAME, 1, "7", "not json");

        var factory = new DefaultKafkaConsumerFactory<>(
                KafkaTestUtils.consumerProps("block-dlt-check", "false", embeddedKafka),
                new StringDeserializer(), new StringDeserializer());
        try (Consumer<String, String> consumer = factory.createConsumer()) {
            embeddedKafka.consumeFromAnEmbeddedTopic(consumer, BlockTopic.DLT);
            ConsumerRecord<String, String> dead = KafkaTestUtils.getSingleRecord(consumer, BlockTopic.DLT, WAIT);
            assertThat(Map.entry(dead.partition(), dead.value())).isEqualTo(Map.entry(1, "not json"));
        }
    }

    private void send(MemberEvent event) {
        kafkaTemplate.send(MemberTopic.NAME, event.memberId().toString(), eventJson.write(event));
    }
}
