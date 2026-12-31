package com.example.messages.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.messages.member.MemberEvent;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.Action;
import com.example.messages.notification.NotificationEvent.DeletedTarget.Kind;
import com.example.messages.notification.NotificationType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 배포하는 순간 Outbox와 Kafka에 남아 있던 이벤트를 새 앱이 이어서 읽어야 하므로 JSON 모양을 확인한다.
 */
class EventJsonTest {

    // Spring Boot가 만드는 ObjectMapper처럼 시각을 ISO 문자열로 적는다
    private final EventJson eventJson = new EventJson(new ObjectMapper()
            .findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS));

    @Test
    @DisplayName("삭제 대상 필드가 없던 때의 JSON도 읽힌다")
    void 옛_JSON을_읽는다() {
        NotificationEvent event = eventJson.read("""
                {"eventId":"0f8fad5b-d9cb-469f-a165-70867728950e","action":"CREATE","type":"FOLLOW",\
                "recipientId":1,"actorId":2,"postId":null,"commentId":null,"occurredAt":"2026-12-20T10:00:00"}""", NotificationEvent.class);

        assertThat(event.action()).isEqualTo(Action.CREATE);
        assertThat(event.recipientId()).isEqualTo(1L);
        assertThat(event.deletedTarget()).isNull();
    }

    @Test
    @DisplayName("적는 JSON의 필드 이름과 값 모양이 분리 전과 같다")
    void 분리_전과_같은_모양으로_적는다() {
        NotificationEvent event = new NotificationEvent("e1", Action.CREATE, NotificationType.COMMENT, 1L, 2L, 3L, 4L,
                LocalDateTime.of(2026, 12, 20, 10, 0, 1), null);

        assertThat(eventJson.write(event)).isEqualTo("{\"eventId\":\"e1\",\"action\":\"CREATE\",\"type\":\"COMMENT\","
                + "\"recipientId\":1,\"actorId\":2,\"postId\":3,\"commentId\":4,\"occurredAt\":\"2026-12-20T10:00:01\","
                + "\"deletedTarget\":null}");
    }

    @Test
    @DisplayName("삭제 이벤트는 직렬화했다가 역직렬화해도 같다")
    void 삭제_이벤트_JSON() {
        NotificationEvent event = NotificationEvent.targetDeleted(Kind.COMMENT, 5L);

        assertThat(eventJson.read(eventJson.write(event), NotificationEvent.class)).isEqualTo(event);
    }

    @Test
    @DisplayName("회원 이벤트는 직렬화했다가 역직렬화해도 같다")
    void 회원_이벤트_JSON() {
        MemberEvent event = MemberEvent.of(1L, 3, "name", "/uploads/a.png", LocalDateTime.of(2026, 12, 23, 10, 0), 2, true);

        assertThat(eventJson.read(eventJson.write(event), MemberEvent.class)).isEqualTo(event);
    }

    @Test
    @DisplayName("tokenVersion과 withdrawalPending이 없던 때의 회원 이벤트는 0과 false로 읽는다")
    void 옛_회원_이벤트를_읽는다() {
        MemberEvent event = eventJson.read("""
                {"eventId":"e1","memberId":1,"version":3,"username":"name","profileImageUrl":null,\
                "suspendedUntil":null,"withdrawn":false,"occurredAt":"2026-12-30T10:00:00"}""", MemberEvent.class);

        assertThat(event.tokenVersion()).isZero();
        assertThat(event.withdrawalPending()).isFalse();
    }

    @Test
    @DisplayName("JSON이 아니면 EventFormatException을 던진다")
    void 읽지_못하면_형식_예외() {
        assertThatThrownBy(() -> eventJson.read("not json", MemberEvent.class))
                .isInstanceOf(EventFormatException.class);
    }
}
