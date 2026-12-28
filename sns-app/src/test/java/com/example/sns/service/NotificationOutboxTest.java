package com.example.sns.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.DeletedTarget;
import com.example.messages.notification.NotificationEvent.DeletedTarget.Kind;
import com.example.messages.json.EventJson;
import com.example.messages.notification.NotificationTopic;
import com.example.messages.notification.NotificationType;
import com.example.sns.entity.Outbox;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.event.OutboxRelay;
import com.example.sns.repository.OutboxRepository;
import com.example.sns.repository.PostLikeRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 알림 이벤트가 같은 트랜잭션에서 Outbox에 적히고, 릴레이가 Kafka에 순서대로 넣는지 확인한다.
 * 받아서 반영하는 것은 notification-app의 테스트가, 두 앱을 잇는 것은 NotificationSplitTest가 본다.
 *
 * 커밋이 있어야 Outbox 줄이 보이므로 이 테스트는 트랜잭션으로 감싸지 않는다.
 * 대신 만든 데이터를 끝나고 직접 지운다. 스케줄러는 테스트 설정에서 꺼 두고 릴레이를 직접 부른다.
 *
 * Kafka는 테스트 안에 띄우는 브로커(@EmbeddedKafka)를 쓴다. 토픽에 들어간 것을 테스트 소비자로 직접 읽는다.
 */
@SpringBootTest(properties = "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}")
// 토픽은 앱이 만들지 않으므로 docker-compose.yml과 같은 조건(자동 생성 끔, 파티션 3)으로 여기서 만든다
@EmbeddedKafka(topics = NotificationTopic.NAME, partitions = 3,
        brokerProperties = "auto.create.topics.enable=false")
class NotificationOutboxTest {

    private static final Duration CONSUME_TIMEOUT = Duration.ofSeconds(10);

    @Autowired
    private PostLikeService postLikeService;

    @Autowired
    private PostService postService;

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private PostLikeRepository postLikeRepository;

    @Autowired
    private EventJson eventJson;

    @Autowired
    private EmbeddedKafkaBroker embeddedKafka;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    private LockProvider lockProvider;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    // Spring Boot가 KafkaTemplate<?, ?>로 등록해서 KafkaTemplate<String, String>으로는 감쌀 빈을 못 찾는다
    @SuppressWarnings("rawtypes")
    @MockitoSpyBean
    private KafkaTemplate kafkaTemplate;

    private User author;
    private User other;
    private User liker;
    private Post post;
    private Post otherPost;

    @BeforeEach
    void setUp() {
        // 다른 테스트가 커밋하고 남긴 줄이 릴레이에 섞이지 않게 비우고 시작한다
        outboxRepository.deleteAllInBatch();

        author = testUsers.create("obauthor");
        other = testUsers.create("obother");
        liker = testUsers.create("obliker");
        post = testPosts.create(author);
        otherPost = testPosts.create(other);
    }

    @AfterEach
    void tearDown() {
        // 한 트랜잭션 안에서 다시 읽어 지운다. 밖에서 읽은 엔티티를 지우면 이미 닫힌 컨텍스트의 것이라 실패한다
        transactionTemplate.executeWithoutResult(status -> {
            postRepository.deleteById(post.getId());
            postRepository.deleteById(otherPost.getId());
            userRepository.deleteById(liker.getId());
            userRepository.deleteById(other.getId());
            userRepository.deleteById(author.getId());
        });
        outboxRepository.deleteAllInBatch();
    }

    @Test
    @DisplayName("좋아요가 커밋되면 Outbox에 한 줄이 남고, 릴레이가 받는 사람 id를 키로 Kafka에 넣는다")
    void 커밋되면_Outbox에_남고_Kafka로_보낸다() {
        postLikeService.like(post.getId(), liker.getUsername());

        assertThat(outboxRepository.findAll()).hasSize(1);

        assertThat(relay.relayPending()).isEqualTo(1);
        assertThat(published(author, 1)).singleElement().satisfies(event -> {
            assertThat(event.action()).isEqualTo(NotificationEvent.Action.CREATE);
            assertThat(event.type()).isEqualTo(NotificationType.POST_LIKE);
            assertThat(event.actorId()).isEqualTo(liker.getId());
            assertThat(event.postId()).isEqualTo(post.getId());
        });

        assertThat(outboxRepository.findAll()).allSatisfy(row -> assertThat(row.getProcessedAt()).isNotNull());
        assertThat(relay.relayPending()).isZero();   // Kafka가 받은 줄은 다시 보내지 않는다
    }

    @Test
    @DisplayName("배치 크기보다 많이 쌓여 있으면 한 차례에 이어서 모두 보내고, Kafka에는 쌓인 순서대로 들어간다")
    void 밀린_행은_이어서_순서대로_보낸다() {
        List<Long> postIds = LongStream.rangeClosed(1, 450).boxed().toList();
        outboxRepository.saveAll(postIds.stream().map(postId -> {
            NotificationEvent event = NotificationEvent.created(
                    author.getId(), liker.getId(), NotificationType.POST_LIKE, postId);
            return new Outbox(NotificationTopic.NAME, event.eventId(), author.getId(), eventJson.write(event),
                    event.occurredAt(), null);
        }).toList());

        relay.relayBacklog();

        assertThat(outboxRepository.findAll()).allSatisfy(row -> assertThat(row.getProcessedAt()).isNotNull());
        assertThat(published(author, 450)).extracting(NotificationEvent::postId).containsExactlyElementsOf(postIds);
    }

    @Test
    @DisplayName("좋아요가 롤백되면 Outbox 줄도 남지 않는다")
    void 롤백되면_Outbox도_없다() {
        transactionTemplate.executeWithoutResult(status -> {
            postLikeService.like(post.getId(), liker.getUsername());
            status.setRollbackOnly();
        });

        assertThat(postLikeRepository.existsByPostAndUser(post, liker)).isFalse();
        assertThat(outboxRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("글 삭제가 커밋되면 삭제 이벤트가 Outbox를 거쳐 키 없이 Kafka로 간다")
    void 글_삭제는_Kafka로_간다() {
        postService.deletePost(post.getId(), author.getUsername(), "USER");

        assertThat(relay.relayPending()).isEqualTo(1);
        await().atMost(CONSUME_TIMEOUT).untilAsserted(() -> assertThat(records())
                .filteredOn(r -> r.key() == null)
                .extracting(r -> eventJson.read(r.value(), NotificationEvent.class).deletedTarget())
                .contains(new DeletedTarget(Kind.POST, post.getId())));
    }

    @Test
    @DisplayName("글 삭제가 롤백되면 Outbox에 삭제 이벤트가 남지 않는다")
    void 삭제가_롤백되면_Outbox도_없다() {
        transactionTemplate.executeWithoutResult(status -> {
            postService.deletePost(post.getId(), author.getUsername(), "USER");
            status.setRollbackOnly();
        });

        assertThat(postRepository.existsById(post.getId())).isTrue();
        assertThat(outboxRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("트랜잭션 밖에서 알림 이벤트를 발행하면 조용히 넘어가지 않고 예외가 난다")
    void 트랜잭션_밖_발행은_예외() {
        NotificationEvent event = NotificationEvent.created(
                author.getId(), liker.getId(), NotificationType.POST_LIKE, post.getId());

        assertThatThrownBy(() -> eventPublisher.publishEvent(event))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(outboxRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("Kafka가 응답하지 않아도 좋아요는 남고, 줄은 시도 횟수를 늘리지 않은 채 다음 차례에 보내진다")
    void 브로커_장애는_횟수를_세지_않고_다시_보낸다() {
        // 브로커가 꺼져 있으면 KafkaTemplate은 실패한 결과를 돌려주지 않고 이렇게 던진다(실제 브로커를 끄고 확인한 모양)
        doThrow(new KafkaException("Send failed", new TimeoutException("Topic notification-events not present in metadata after 5000 ms.")))
                .when(kafkaTemplate).send(any(ProducerRecord.class));

        postLikeService.like(post.getId(), liker.getUsername());
        for (int i = 0; i < 10; i++) {
            assertThat(relay.relayPending()).isZero();
        }

        assertThat(postLikeRepository.existsByPostAndUser(post, liker)).isTrue();
        Outbox row = outboxRepository.findAll().get(0);
        assertThat(row.getProcessedAt()).isNull();
        assertThat(row.getAttempts()).isZero();   // 셌다면 브로커가 잠깐 멈춘 사이에 실패로 확정됐을 것이다
        assertThat(row.getFailedAt()).isNull();

        Mockito.reset(kafkaTemplate);
        assertThat(relay.relayPending()).isEqualTo(1);
        assertThat(published(author, 1)).hasSize(1);
    }

    @Test
    @DisplayName("줄 자체가 문제인 실패는 상한만큼 세고 실패로 확정해 더 보내지 않는다")
    void 줄_문제는_상한을_넘으면_실패로_확정한다() {
        doReturn(failed(new RecordTooLargeException("메시지가 너무 큼"))).when(kafkaTemplate).send(any(ProducerRecord.class));
        postLikeService.like(post.getId(), liker.getUsername());

        for (int i = 0; i < 10; i++) {
            relay.relayPending();
        }

        Outbox row = outboxRepository.findAll().get(0);
        assertThat(row.getAttempts()).isEqualTo(5);
        assertThat(row.getFailedAt()).isNotNull();
        assertThat(row.getLastError()).contains("메시지가 너무 큼");
    }

    @Test
    @DisplayName("한 사람의 전송이 실패하면 그 사람의 뒤 줄은 Kafka에 들어갔어도 다시 보내, 마지막에 순서가 맞는다")
    void 실패한_사람의_뒤_줄은_다시_보낸다() {
        // author에게 가는 첫 메시지만 응답이 조금 늦게 실패로 온다. 나머지는 실제로 보낸다
        CompletableFuture<SendResult<String, String>> lateFailure = CompletableFuture.supplyAsync(() -> {
            throw new TimeoutException("일시 장애");
        }, CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS));
        doReturn(lateFailure).doCallRealMethod()
                .when(kafkaTemplate).send(argThat((ProducerRecord<String, String> record) -> record != null
                        && record.topic().equals(NotificationTopic.NAME)
                        && record.key().equals(author.getId().toString())));

        postLikeService.like(post.getId(), liker.getUsername());       // author: 좋아요 (실패)
        postLikeService.unlike(post.getId(), liker.getUsername());     // author: 취소 (Kafka에 들어감)
        postLikeService.like(otherPost.getId(), liker.getUsername());  // other: 좋아요

        assertThat(relay.relayPending()).isEqualTo(1);   // other 것만 처리됨, author의 취소는 들어갔어도 처리됨으로 적지 않음
        assertThat(outboxRepository.findAll()).filteredOn(row -> row.getProcessedAt() == null).hasSize(2);

        Mockito.reset(kafkaTemplate);
        assertThat(relay.relayPending()).isEqualTo(2);   // author의 좋아요, 취소를 순서대로 다시 보냄

        // 파티션에는 author의 취소, 좋아요, 취소가 차례로 있다. 이 순서를 받은 알림 앱이 알림을 남기지 않는 것은
        // notification-app의 NotificationConsumeTest가 본다
        assertThat(published(author, 3)).extracting(NotificationEvent::action).containsExactly(
                NotificationEvent.Action.CANCEL, NotificationEvent.Action.CREATE, NotificationEvent.Action.CANCEL);
        assertThat(published(other, 1)).hasSize(1);
    }

    @Test
    @DisplayName("정리는 기준 시각 전에 처리된 줄만 지우고, 처리 안 된 줄과 실패한 줄은 남긴다")
    void 처리된_오래된_줄만_지운다() {
        postLikeService.like(post.getId(), liker.getUsername());
        relay.relayPending();
        postLikeService.like(otherPost.getId(), liker.getUsername());   // 아직 처리 안 됨

        int deleted = relay.deleteProcessedBefore(LocalDateTime.now().plusSeconds(1));

        assertThat(deleted).isEqualTo(1);
        assertThat(outboxRepository.findAll()).singleElement()
                .satisfies(row -> assertThat(row.getProcessedAt()).isNull());
    }

    @Test
    @DisplayName("ShedLock 잠금은 한 번에 한 쪽만 잡는다. 서버 두 대가 같은 차례를 돌지 않는 원리다")
    void 잠금은_한_쪽만_잡는다() {
        LockConfiguration config = new LockConfiguration(
                Instant.now(), "obTestLock", Duration.ofSeconds(30), Duration.ZERO);

        Optional<SimpleLock> server1 = lockProvider.lock(config);
        Optional<SimpleLock> server2 = lockProvider.lock(config);

        assertThat(server1).isPresent();
        assertThat(server2).isEmpty();

        server1.get().unlock();
        Optional<SimpleLock> afterRelease = lockProvider.lock(config);
        assertThat(afterRelease).isPresent();
        afterRelease.get().unlock();
    }

    private static CompletableFuture<SendResult<String, String>> failed(Throwable cause) {
        return CompletableFuture.failedFuture(cause);
    }

    /** recipient에게 가는 이벤트가 토픽에 count건 들어올 때까지 기다려, 들어간 순서대로 돌려준다 */
    private List<NotificationEvent> published(User recipient, int count) {
        List<NotificationEvent> events = new ArrayList<>();
        await().atMost(CONSUME_TIMEOUT).untilAsserted(() -> {
            events.clear();
            records().stream()
                    .filter(r -> recipient.getId().toString().equals(r.key()))
                    .forEach(r -> events.add(eventJson.read(r.value(), NotificationEvent.class)));
            assertThat(events).hasSizeGreaterThanOrEqualTo(count);
        });
        return events;
    }

    /** 토픽에 지금까지 들어간 것을 처음부터 읽는다 */
    private List<ConsumerRecord<String, String>> records() {
        var consumerFactory = new DefaultKafkaConsumerFactory<>(
                KafkaTestUtils.consumerProps(UUID.randomUUID().toString(), "false", embeddedKafka),
                new StringDeserializer(), new StringDeserializer());
        try (Consumer<String, String> consumer = consumerFactory.createConsumer()) {
            List<TopicPartition> partitions = consumer.partitionsFor(NotificationTopic.NAME).stream()
                    .map(p -> new TopicPartition(p.topic(), p.partition()))
                    .toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Map<TopicPartition, Long> ends = consumer.endOffsets(partitions);
            List<ConsumerRecord<String, String>> records = new ArrayList<>();
            while (partitions.stream().anyMatch(p -> consumer.position(p) < ends.get(p))) {
                consumer.poll(Duration.ofMillis(100)).forEach(records::add);
            }
            return records;
        }
    }
}
