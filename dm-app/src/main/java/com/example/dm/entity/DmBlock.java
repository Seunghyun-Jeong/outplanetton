package com.example.dm.entity;

import com.example.messages.block.BlockEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.io.Serializable;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * DM이 읽는 차단 사본. 차단 이벤트로만 만들고 바꾼다. 차단 테이블은 본 앱의 스키마에 있어 읽을 수 없다.
 *
 * 해제해도 지우지 않고 blocked만 false로 둔다. 늦게 온 옛 차단 이벤트를 버전으로 거르려는 것이다.
 */
@Entity
@Table(name = "dm_block", indexes = {
        // 양방향 확인과 탈퇴 정리는 차단당한 쪽으로도 찾는다
        @Index(name = "idx_dm_block_blocked", columnList = "blocked_id")
})
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DmBlock {

    @Embeddable
    public record Key(@Column(name = "blocker_id") Long blockerId,
                      @Column(name = "blocked_id") Long blockedId) implements Serializable {
    }

    @EmbeddedId
    private Key id;

    /** 마지막으로 반영한 이벤트의 차단한 회원 버전 */
    private long version;

    private boolean blocked;

    public DmBlock(BlockEvent event) {
        this.id = new Key(event.blockerId(), event.blockedId());
        this.version = event.version();
        this.blocked = event.blocked();
    }
}
