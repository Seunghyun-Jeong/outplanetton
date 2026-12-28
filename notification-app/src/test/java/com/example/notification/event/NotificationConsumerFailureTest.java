package com.example.notification.event;

import static com.example.messages.logging.LogCapture.requestId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.example.messages.notification.NotificationEvent;
import com.example.messages.json.EventJson;
import com.example.messages.logging.LogCapture;
import com.example.messages.notification.NotificationTopic;
import com.example.messages.notification.NotificationType;
import com.example.notification.entity.Notification;
import com.example.notification.repository.NotificationRepository;
import com.example.notification.service.NotificationService;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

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
    private EventJson eventJson;

    @Autowired
    private MeterRegistry registry;

    @Autowired
    private KafkaListenerEndpointRegistry listenerRegistry;

    @MockitoSpyBean
    private NotificationService notificationService;

    @Autowired
    private NotificationRepository notificationRepository;

    private final Long author = 1L;
    private final Long liker = 2L;
    private final Long otherLiker = 3L;
    private final Long post = 10L;
    private double retriesBefore;
    private double deadLettersBefore;
    private final List<List<String>> batches = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        retriesBefore = count("notification.consume.retry");
        deadLettersBefore = count("notification.consume.dlt");
    }

    @AfterEach
    void tearDown() {
        // 앞 테스트의 알림과 마지막 행동 기록이 남으면 같은 좋아요가 중복으로 걸러진다
        notificationRepository.deleteAll();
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

        kafkaTemplate.send(NotificationTopic.NAME, author.toString(), broken);

        ConsumerRecord<String, String> dead = awaitDeadLetter(r -> broken.equals(r.value()));
        assertThat(dead.key()).isEqualTo(author.toString());
        assertThat(dead.headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_MESSAGE)).isNotNull();
        verify(notificationService, never()).applyAll(any());
        awaitOneDeadLetterCounted();
        assertThat(count("notification.consume.retry") - retriesBefore).isZero();
    }

    @Test
    @DisplayName("계속 실패하는 메시지는 재시도 뒤 DLT로 가고, 같은 키의 뒤 메시지는 막히지 않고 반영된다")
    void 계속_실패하면_DLT로_가고_뒤_메시지는_막히지_않는다() {
        NotificationEvent poison = likeFrom(liker);
        NotificationEvent healthy = likeFrom(otherLiker);
        failAlways(poison);
        restartRecordingBatches(() -> { });

        send(poison);
        send(healthy);

        await().atMost(TIMEOUT).untilAsserted(() ->
                assertThat(likeNotificationsFrom(otherLiker)).hasSize(1));
        ConsumerRecord<String, String> dead = awaitDeadLetter(r -> r.value().contains(poison.eventId()));
        assertThat(dead.key()).isEqualTo(author.toString());
        assertThat(new String(dead.headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_MESSAGE).value()))
                .contains("계속 실패하는 메시지");
        assertThat(deliveries(poison)).isEqualTo(4);
        assertThat(likeNotifications()).isEmpty();
        awaitOneDeadLetterCounted();
        assertThat(count("notification.consume.retry") - retriesBefore).isEqualTo(3);
    }

    @Test
    @DisplayName("배치 가운데 한 건이 계속 실패해도 나머지는 저장되고, 그 한 건만 재시도 뒤 DLT로 간다")
    void 배치에서_실패한_건만_DLT로_간다() {
        NotificationEvent before = likeFrom(otherLiker);
        NotificationEvent poison = likeFrom(liker);
        NotificationEvent after = likeFrom(4L);
        failAlways(poison);

        sendAsOneBatch(eventJson.write(before), eventJson.write(poison), eventJson.write(after));

        awaitLikesFrom(otherLiker, 4L);
        awaitDeadLetter(r -> r.value().contains(poison.eventId()));
        awaitOneDeadLetterCounted();
        assertThat(deliveries(poison)).isEqualTo(4);
        assertThat(likeNotifications()).isEmpty();
        assertThat(count("notification.consume.retry") - retriesBefore).isEqualTo(3);
    }

    @Test
    @DisplayName("배치에서 실패한 건이 다시 받았을 때 배치째 성공해도 재시도로 한 번 센다")
    void 배치로_다시_받아_성공해도_재시도로_센다() {
        // 배치 반영과 건별 반영에서 한 번씩 실패하고, 다시 받은 배치에서는 성공한다
        NotificationEvent flaky = likeFrom(liker);
        doThrow(new TransientDataAccessResourceException("일시 오류"))
                .doThrow(new TransientDataAccessResourceException("일시 오류"))
                .doCallRealMethod()
                .when(notificationService).applyAll(argThat(events -> contains(events, flaky)));

        sendAsOneBatch(eventJson.write(likeFrom(otherLiker)), eventJson.write(flaky),
                eventJson.write(likeFrom(4L)));

        awaitLikesFrom(otherLiker, liker, 4L);
        // 배치로 반영하면 커밋 뒤에 재시도를 세므로, 알림이 보여도 아직 세기 전일 수 있다
        await().atMost(TIMEOUT).untilAsserted(() ->
                assertThat(count("notification.consume.retry") - retriesBefore).isEqualTo(1));
        assertThat(count("notification.consume.dlt") - deadLettersBefore).isZero();
    }

    @Test
    @DisplayName("배치 가운데 깨진 JSON이 있으면 그 건만 재시도 없이 DLT로 가고 앞뒤는 저장된다")
    void 배치_가운데_깨진_JSON() {
        String broken = "{깨진 JSON " + UUID.randomUUID();

        sendAsOneBatch(eventJson.write(likeFrom(otherLiker)), broken, eventJson.write(likeFrom(4L)));

        awaitLikesFrom(otherLiker, 4L);
        awaitDeadLetter(r -> broken.equals(r.value()));
        awaitOneDeadLetterCounted();
        assertThat(count("notification.consume.retry") - retriesBefore).isZero();
    }

    @Test
    @DisplayName("한 배치로 받아도 이벤트마다 결과 로그에 자기 요청 ID가 붙고, 헤더가 없는 이벤트도 처리한다")
    void 배치의_결과_로그에_각자의_ID() {
        NotificationEvent first = likeFrom(liker);
        NotificationEvent second = likeFrom(otherLiker);
        NotificationEvent noHeader = likeFrom(4L);

        try (LogCapture logs = LogCapture.capture()) {
            sendAsOneBatch(record(first, "a".repeat(32)), record(second, "b".repeat(32)), record(noHeader, null),
                    record(first, "c".repeat(32)));

            awaitLikesFrom(liker, otherLiker, 4L);
            // 앞 테스트의 메시지가 다시 올 수 있어 이 테스트의 eventId만 본다
            await().atMost(TIMEOUT).untilAsserted(() -> assertThat(logs.containing(first.eventId())).hasSize(2));
            assertThat(logs.containing(first.eventId()))
                    .extracting(event -> requestId(event) + " " + event.getFormattedMessage().split("결과=")[1])
                    .containsExactly("a".repeat(32) + " 반영", "c".repeat(32) + " 넘김(이미 처리한 이벤트)");
            assertThat(logs.containing(second.eventId())).extracting(LogCapture::requestId)
                    .containsExactly("b".repeat(32));
            assertThat(logs.containing(noHeader.eventId())).extracting(LogCapture::requestId)
                    .containsExactly((String) null);
        }
    }

    @Test
    @DisplayName("배치가 롤백돼 한 건씩 다시 반영해도 결과 로그는 한 번만 남고, 실패 로그와 DLT 메시지에 요청 ID가 있다")
    void 롤백된_배치의_결과는_남기지_않는다() {
        NotificationEvent before = likeFrom(otherLiker);
        NotificationEvent poison = likeFrom(liker);
        failAlways(poison);

        try (LogCapture logs = LogCapture.capture()) {
            sendAsOneBatch(record(before, "a".repeat(32)), record(poison, "b".repeat(32)));

            ConsumerRecord<String, String> dead = awaitDeadLetter(r -> r.value().contains(poison.eventId()));
            assertThat(dead.headers().lastHeader("X-Request-Id").value())
                    .asString(StandardCharsets.UTF_8).isEqualTo("b".repeat(32));
            awaitLikesFrom(otherLiker);
            assertThat(logs.containing(before.eventId())).extracting(LogCapture::requestId)
                    .containsExactly("a".repeat(32));
            assertThat(logs.containing(poison.eventId())).isEmpty();
            assertThat(logs.containing("알림 이벤트를 반영하지 못했다: partition")).isNotEmpty()
                    .extracting(LogCapture::requestId).containsOnly("b".repeat(32));
        }
    }

    private ProducerRecord<String, String> record(NotificationEvent event, String requestId) {
        ProducerRecord<String, String> record = new ProducerRecord<>(
                NotificationTopic.NAME, author.toString(), eventJson.write(event));
        if (requestId != null) {
            record.headers().add("X-Request-Id", requestId.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    /** DLT에 메시지가 보인 뒤에 건수를 세므로 기다려야 한다 */
    private void awaitOneDeadLetterCounted() {
        await().atMost(TIMEOUT).untilAsserted(() ->
                assertThat(count("notification.consume.dlt") - deadLettersBefore).isEqualTo(1));
    }

    private void failAlways(NotificationEvent poison) {
        doAnswer(invocation -> {
            if (contains(invocation.getArgument(0), poison)) {
                throw new IllegalStateException("계속 실패하는 메시지");
            }
            return invocation.callRealMethod();
        }).when(notificationService).applyAll(any());
    }

    private static boolean contains(List<NotificationEvent> events, NotificationEvent target) {
        return events != null && events.stream().anyMatch(event -> event.eventId().equals(target.eventId()));
    }

    /** 컨테이너를 멈춘 동안 쌓아 두고 시작해서, 여러 건이 한 배치로 오게 만든다 */
    private void sendAsOneBatch(String... payloads) {
        sendAsOneBatch(Arrays.stream(payloads)
                .map(payload -> new ProducerRecord<>(NotificationTopic.NAME, author.toString(), payload))
                .<ProducerRecord<String, String>>toArray(ProducerRecord[]::new));
    }

    @SafeVarargs
    private void sendAsOneBatch(ProducerRecord<String, String>... records) {
        restartRecordingBatches(() -> {
            for (ProducerRecord<String, String> record : records) {
                kafkaTemplate.send(record).join();
            }
        });
        await().atMost(TIMEOUT).untilAsserted(() -> assertThat(batches).isNotEmpty());
        assertThat(batches.get(0)).containsExactly(
                Arrays.stream(records).map(ProducerRecord::value).toArray(String[]::new));
    }

    /** 리스너가 받는 배치를 기록한다. 인터셉터는 컨테이너를 다시 시작해야 적용된다 */
    @SuppressWarnings("unchecked")
    private void restartRecordingBatches(Runnable whileStopped) {
        var container = (ConcurrentMessageListenerContainer<String, String>)
                listenerRegistry.getListenerContainers().iterator().next();
        container.stop();
        whileStopped.run();
        container.setBatchInterceptor((records, consumer) -> {
            List<String> values = new ArrayList<>();
            records.forEach(record -> values.add(record.value()));
            batches.add(values);
            return records;
        });
        container.start();
    }

    /** 이 이벤트가 리스너에 전달된 횟수. 첫 시도와 재시도를 합친 것이다 */
    private long deliveries(NotificationEvent event) {
        return batches.stream().flatMap(List::stream).filter(value -> value.contains(event.eventId())).count();
    }

    private void awaitLikesFrom(Long... actors) {
        await().atMost(TIMEOUT).untilAsserted(() -> assertThat(notificationRepository.findAll())
                .extracting(Notification::getActorId).containsExactlyInAnyOrder(actors));
    }

    private NotificationEvent likeFrom(Long actor) {
        return new NotificationEvent(UUID.randomUUID().toString(), NotificationEvent.Action.CREATE,
                NotificationType.POST_LIKE, author, actor, post, null, LocalDateTime.now(), null);
    }

    private void send(NotificationEvent event) {
        kafkaTemplate.send(NotificationTopic.NAME, author.toString(), eventJson.write(event));
    }

    private List<Notification> likeNotifications() {
        return likeNotificationsFrom(liker);
    }

    private List<Notification> likeNotificationsFrom(Long actor) {
        return notificationRepository.findAll().stream()
                .filter(n -> n.getRecipientId().equals(author) && n.getActorId().equals(actor)
                        && n.getType() == NotificationType.POST_LIKE && post.equals(n.getPostId()))
                .toList();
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
