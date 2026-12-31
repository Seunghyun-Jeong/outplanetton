package com.example.messages.member;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 가입, 이름과 사진 변경, 정지와 해제, 탈퇴 때 본 앱이 발행하는 이벤트. DM은 이것을 받아 회원 사본을 만든다.
 *
 * 바뀐 값만이 아니라 회원 상태 전체를 담는다. 최신 이벤트 하나만 반영하면 사본이 맞고, 하나를 놓쳐도 다음 이벤트가 바로잡는다.
 * version은 회원 행의 버전이라, 받는 쪽은 사본보다 큰 것만 반영해 중복과 순서 뒤바뀜을 거른다.
 * 정지는 여부가 아니라 종료 시각을 담는다. 기간이 끝나 풀릴 때는 이벤트가 없다.
 * 탈퇴를 요청해 유예 중이면 withdrawalPending이 true다. 취소하면 false로 돌아오므로 받는 쪽은 지우지 않고 가리기만 한다.
 * 완전히 삭제한 이벤트는 withdrawn이 true이고 이름과 사진을 담지 않는다.
 */
public record MemberEvent(
        String eventId,
        Long memberId,
        long version,
        String username,
        String profileImageUrl,
        LocalDateTime suspendedUntil,
        boolean withdrawn,
        LocalDateTime occurredAt,
        long tokenVersion,
        boolean withdrawalPending
) {
    public static MemberEvent of(Long memberId, long version, String username, String profileImageUrl,
                                 LocalDateTime suspendedUntil, long tokenVersion, boolean withdrawalPending) {
        return new MemberEvent(UUID.randomUUID().toString(), memberId, version, username, profileImageUrl,
                suspendedUntil, false, LocalDateTime.now(), tokenVersion, withdrawalPending);
    }

    public static MemberEvent withdrawn(Long memberId, long version) {
        return new MemberEvent(UUID.randomUUID().toString(), memberId, version, null, null, null, true,
                LocalDateTime.now(), 0, false);
    }

    /** 정지 중인지 판단하는 규칙. 회원 엔티티와 DM 회원 사본이 같이 쓴다 */
    public static boolean isSuspensionActive(LocalDateTime suspendedUntil) {
        return suspendedUntil != null && suspendedUntil.isAfter(LocalDateTime.now());
    }
}
