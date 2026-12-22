package com.example.sns.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.example.sns.entity.Notification;
import com.example.sns.entity.Post;
import com.example.sns.entity.User;
import com.example.sns.repository.NotificationRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.NotificationService;
import com.example.sns.support.TestUsers;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 소비 중 오류가 나면 재시도하고, 끝내 안 되는 메시지는 DLT로 보내되 뒤 메시지는 막지 않는지 내장 Kafka로 확인한다.
 * 재시도 간격은 속성으로 20ms로 줄였다(운영 기본은 1초, 2초, 4초).
 *
 * 소비자가 커밋하는 데이터를 쓰므로 트랜잭션으로 감싸지 않고, 끝나고 직접 지운다.
 */
@SpringBootTest(properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "spring.kafka.listener.auto-startup=true",
        "notification.consumer.retry.initial-interval=20ms"
})
@EmbeddedKafka(topics = {NotificationTopic.NAME, NotificationTopic.DLT}, partitions = 3,
        brokerProperties = "auto.create.topics.enable=false")
class NotificationConsumerFailureTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private EmbeddedKafkaBroker embeddedKafka;

    @Autowired
    private NotificationEventJson eventJson;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private MeterRegistry registry;

    @MockitoSpyBean
    private NotificationService notificationService;

    private User author;
    private User liker;
    private User otherLiker;
    private Post post;
    private double retriesBefore;
    private double deadLettersBefore;

    @BeforeEach
    void setUp() {
        author = testUsers.create("kauthor");
        liker = testUsers.create("kliker");
        otherLiker = testUsers.create("kliker2");
        Post p = new Post();
        p.setAuthor(author);
        p.setContent("글");
        p.setImageUrl("/uploads/test.png");
        p.setCreatedAt(LocalDateTime.now());
        post = postRepository.save(p);
        retriesBefore = count("notification.consume.retry");
        deadLettersBefore = count("notification.consume.dlt");
    }

    @AfterEach
    void tearDown() {
        transactionTemplate.executeWithoutResult(status -> {
            notificationRepository.deleteAll(notificationRepository.findAll().stream()
                    .filter(n -> n.getRecipientId().equals(author.getId())).toList());
            postRepository.deleteById(post.getId());
            userRepository.deleteById(otherLiker.getId());
            userRepository.deleteById(liker.getId());
            userRepository.deleteById(author.getId());
        });
    }

    @Test
    @DisplayName("반영 중 일시 오류가 한 번 나면 재시도해서 알림이 생기고 재시도로 센다")
    void 일시_오류는_재시도해서_반영한다() {
        doThrow(new TransientDataAccessResourceException("일시 오류")).doCallRealMethod()
                .when(notificationService).apply(any());

        send(likeFrom(liker));

        await().atMost(TIMEOUT).untilAsserted(() -> assertThat(likeNotifications()).hasSize(1));
        assertThat(count("notification.consume.retry") - retriesBefore).isEqualTo(1);
        assertThat(count("notification.consume.dlt") - deadLettersBefore).isZero();
    }

    @Test
    @DisplayName("재시도가 없으면 재시도 메트릭은 0이다")
    void 정상_반영은_재시도로_세지_않는다() {
        send(likeFrom(liker));

        await().atMost(TIMEOUT).untilAsserted(() -> assertThat(likeNotifications()).hasSize(1));
        assertThat(count("notification.consume.retry") - retriesBefore).isZero();
    }

    @Test
    @DisplayName("읽을 수 없는 JSON은 재시도 없이 바로 DLT로 간다")
    void 읽을_수_없는_JSON은_바로_DLT로_간다() {
        String broken = "{깨진 JSON " + UUID.randomUUID();

        kafkaTemplate.send(NotificationTopic.NAME, author.getId().toString(), broken);

        ConsumerRecord<String, String> dead = awaitDeadLetter(r -> broken.equals(r.value()));
        assertThat(dead.key()).isEqualTo(author.getId().toString());
        assertThat(dead.headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_MESSAGE)).isNotNull();
        verify(notificationService, never()).apply(any());
        assertThat(count("notification.consume.retry") - retriesBefore).isZero();
        assertThat(count("notification.consume.dlt") - deadLettersBefore).isEqualTo(1);
    }

    @Test
    @DisplayName("계속 실패하는 메시지는 재시도 뒤 DLT로 가고, 같은 키의 뒤 메시지는 막히지 않고 반영된다")
    void 계속_실패하면_DLT로_가고_뒤_메시지는_막히지_않는다() {
        NotificationEvent poison = likeFrom(liker);
        NotificationEvent healthy = likeFrom(otherLiker);
        doAnswer(invocation -> {
            NotificationEvent event = invocation.getArgument(0);
            if (event.eventId().equals(poison.eventId())) {
                throw new IllegalStateException("계속 실패하는 메시지");
            }
            return invocation.callRealMethod();
        }).when(notificationService).apply(any());

        send(poison);
        send(healthy);

        await().atMost(TIMEOUT).untilAsserted(() ->
                assertThat(notificationRepository.findByRecipientIdAndActorIdAndTypeAndPostId(
                        author.getId(), otherLiker.getId(), Notification.Type.POST_LIKE, post.getId())).hasSize(1));
        ConsumerRecord<String, String> dead = awaitDeadLetter(r -> r.value().contains(poison.eventId()));
        assertThat(dead.key()).isEqualTo(author.getId().toString());
        assertThat(new String(dead.headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_MESSAGE).value()))
                .contains("계속 실패하는 메시지");
        verify(notificationService, times(4)).apply(argThat(e -> e != null && e.eventId().equals(poison.eventId())));
        assertThat(likeNotifications()).isEmpty();
        assertThat(count("notification.consume.retry") - retriesBefore).isEqualTo(3);
        assertThat(count("notification.consume.dlt") - deadLettersBefore).isEqualTo(1);
    }

    private NotificationEvent likeFrom(User actor) {
        return new NotificationEvent(UUID.randomUUID().toString(), NotificationEvent.Action.CREATE,
                Notification.Type.POST_LIKE, author.getId(), actor.getId(), post.getId(), null, LocalDateTime.now(), null);
    }

    private void send(NotificationEvent event) {
        kafkaTemplate.send(NotificationTopic.NAME, author.getId().toString(), eventJson.write(event));
    }

    private List<Notification> likeNotifications() {
        return notificationRepository.findByRecipientIdAndActorIdAndTypeAndPostId(
                author.getId(), liker.getId(), Notification.Type.POST_LIKE, post.getId());
    }

    private double count(String name) {
        var counter = registry.find(name).counter();
        return counter == null ? 0 : counter.count();
    }

    /** DLT를 처음부터 읽어 조건에 맞는 메시지가 올 때까지 기다린다. 앞 테스트가 남긴 메시지가 섞여 있으므로 조건으로 고른다 */
    private ConsumerRecord<String, String> awaitDeadLetter(Predicate<ConsumerRecord<String, String>> match) {
        var consumerFactory = new DefaultKafkaConsumerFactory<>(
                KafkaTestUtils.consumerProps(UUID.randomUUID().toString(), "false", embeddedKafka),
                new StringDeserializer(), new StringDeserializer());
        AtomicReference<ConsumerRecord<String, String>> found = new AtomicReference<>();
        try (Consumer<String, String> consumer = consumerFactory.createConsumer()) {
            embeddedKafka.consumeFromAnEmbeddedTopic(consumer, NotificationTopic.DLT);
            await().atMost(TIMEOUT).until(() -> {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (match.test(record)) {
                        found.set(record);
                    }
                }
                return found.get() != null;
            });
        }
        return found.get();
    }
}
