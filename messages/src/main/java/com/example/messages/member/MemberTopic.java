package com.example.messages.member;

/**
 * 회원 이벤트 토픽 이름. 키는 회원 id다. 토픽을 인프라(docker-compose.yml)가 만드는 것과 DLT의 규칙은 NotificationTopic과 같다.
 */
public final class MemberTopic {

    public static final String NAME = "member-events";

    public static final String DLT = NAME + ".DLT";

    private MemberTopic() {
    }
}
