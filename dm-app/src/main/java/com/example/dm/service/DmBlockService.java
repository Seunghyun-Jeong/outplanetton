package com.example.dm.service;

import com.example.dm.entity.DmBlock;
import com.example.dm.entity.DmMember;
import com.example.dm.repository.DmBlockRepository;
import com.example.dm.repository.DmMemberRepository;
import com.example.messages.block.BlockEvent;
import jakarta.persistence.EntityManager;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 차단 사본. 차단 이벤트를 반영하고 차단 관계를 판정한다. 사본보다 버전이 큰 이벤트만 반영하므로 중복도 여기서 걸러진다.
 */
@Service
@RequiredArgsConstructor
public class DmBlockService {
    private final DmBlockRepository dmBlockRepository;
    private final DmMemberRepository dmMemberRepository;
    private final EntityManager entityManager;

    /**
     * 사본이 바뀌었으면 true. 중복이거나 더 오래된 이벤트, 탈퇴한 회원이 낀 이벤트면 false.
     * 회원 사본이 아직 없으면 반영한다. 회원 이벤트와 토픽이 달라 차단 이벤트가 먼저 올 수 있다.
     */
    @Transactional
    public boolean apply(BlockEvent event) {
        if (dmMemberRepository.findAllById(List.of(event.blockerId(), event.blockedId())).stream()
                .anyMatch(DmMember::isWithdrawn)) {
            return false;
        }
        DmBlock.Key key = new DmBlock.Key(event.blockerId(), event.blockedId());
        if (!dmBlockRepository.existsById(key)) {
            // save를 쓰지 않는 이유는 DmMemberService.apply와 같다
            entityManager.persist(new DmBlock(event));
            return true;
        }
        return dmBlockRepository.updateIfNewer(key, event.version(), event.blocked()) > 0;
    }

    /** blockerId가 blockedId를 차단 중인지 (한 방향) */
    public boolean isBlocking(Long blockerId, Long blockedId) {
        return dmBlockRepository.existsByIdAndBlockedTrue(new DmBlock.Key(blockerId, blockedId));
    }

    /** candidates 중 userId를 차단 중인 사람 */
    public Set<Long> blockersOf(Long userId, Collection<Long> candidates) {
        return dmBlockRepository.findBlockersOf(userId, candidates);
    }

    /** candidates 중 userId가 차단 중인 사람 */
    public Set<Long> blockedBy(Long userId, Collection<Long> candidates) {
        return dmBlockRepository.findBlockedBy(userId, candidates);
    }

    /** 탈퇴하는 사람이 낀 차단 사본을 양방향 모두 지운다 */
    @Transactional
    public void deleteAllOf(Long userId) {
        dmBlockRepository.deleteByBlockerId(userId);
        dmBlockRepository.deleteByBlockedId(userId);
    }
}
