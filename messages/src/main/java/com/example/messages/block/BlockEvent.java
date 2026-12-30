package com.example.messages.block;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 차단과 해제 때 본 앱이 발행하는 이벤트. DM은 이것을 받아 차단 사본을 만든다.
 *
 * version은 차단한 회원 행의 버전이다. 받는 쪽은 사본보다 큰 것만 반영해 중복과 순서 뒤바뀜을 거른다.
 * blocked가 true면 차단, false면 해제다.
 */
public record BlockEvent(
        String eventId,
        Long blockerId,
        Long blockedId,
        long version,
        boolean blocked,
        LocalDateTime occurredAt
) {
    public static BlockEvent block(Long blockerId, Long blockedId, long version) {
        return of(blockerId, blockedId, version, true);
    }

    public static BlockEvent unblock(Long blockerId, Long blockedId, long version) {
        return of(blockerId, blockedId, version, false);
    }

    private static BlockEvent of(Long blockerId, Long blockedId, long version, boolean blocked) {
        return new BlockEvent(UUID.randomUUID().toString(), blockerId, blockedId, version, blocked,
                LocalDateTime.now());
    }
}
