package com.example.sns.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.messages.logging.LogCapture;
import com.example.messages.member.MemberTopic;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.annotation.DirtiesContext;

/** 없는 브로커 주소로 보내 실패시킨다. 컨텍스트를 따로 띄우므로 DB도 따로 쓴다 */
@SpringBootTest(properties = {
        "spring.kafka.bootstrap-servers=localhost:1",
        "spring.kafka.producer.properties.max.block.ms=100",
        "spring.datasource.url=jdbc:h2:mem:sendfailure;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1"
})
@DirtiesContext
class KafkaSendFailureLogTest {

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Test
    @DisplayName("Kafka 전송 실패 로그에 이벤트 내용이 남지 않는다")
    void 전송_실패_로그에_내용이_없다() {
        try (LogCapture logs = LogCapture.capture()) {
            assertThatThrownBy(() ->
                    kafkaTemplate.send(MemberTopic.NAME, "7", "{\"username\":\"secretnick\"}"))
                    .isInstanceOf(KafkaException.class);

            assertThat(logs.containing("Exception thrown when sending")).hasSize(1);
            assertThat(logs.containing("secretnick")).isEmpty();
        }
    }
}
