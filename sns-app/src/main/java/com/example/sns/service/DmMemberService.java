package com.example.sns.service;

import com.example.messages.member.MemberEvent;
import com.example.sns.entity.DmMember;
import com.example.sns.repository.DmMemberRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회원 이벤트를 DM 회원 사본에 반영한다. 사본보다 버전이 큰 이벤트만 반영하므로 중복도 여기서 걸러져
 * 처리한 이벤트를 따로 기록하지 않는다.
 */
@Service
@RequiredArgsConstructor
public class DmMemberService {
    private final DmMemberRepository dmMemberRepository;
    private final ChatService chatService;
    private final EntityManager entityManager;

    @Transactional
    public void apply(MemberEvent event) {
        if (!dmMemberRepository.existsById(event.memberId())) {
            // save는 있으면 덮어쓰는 merge라 쓰지 않는다. 그 사이 다른 소비자가 넣었으면 PK 충돌로 실패하고 재시도에서 UPDATE로 간다
            entityManager.persist(new DmMember(event));
        } else if (event.withdrawn()) {
            dmMemberRepository.withdraw(event.memberId(), event.version());
        } else {
            dmMemberRepository.updateIfNewer(event.memberId(), event.version(), event.username(),
                    event.profileImageUrl(), event.suspendedUntil());
        }
        if (event.withdrawn()) {
            chatService.deleteAllOf(event.memberId());
        }
    }
}
