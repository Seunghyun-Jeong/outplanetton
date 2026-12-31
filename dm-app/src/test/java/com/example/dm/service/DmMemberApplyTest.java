package com.example.dm.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.messages.json.EventJson;
import com.example.messages.member.MemberEvent;
import com.example.dm.entity.DmMember;
import com.example.dm.repository.DmMemberRepository;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/** 회원 이벤트를 DM 회원 사본에 반영하는 규칙. 두 번 오거나 순서가 바뀌어도 결과가 같아야 한다 */
@SpringBootTest
@Transactional
class DmMemberApplyTest {

    // 회원 테이블과 외래 키가 없어 아무 id나 쓴다. TestMembers가 만드는 사본과 겹치지 않게 큰 값을 쓴다
    private static final Long ID = 900_000L;

    @Autowired
    private DmMemberService dmMemberService;

    @Autowired
    private DmMemberRepository dmMemberRepository;

    @Autowired
    private EventJson eventJson;

    @Test
    @DisplayName("가입, 이름 변경, 사진 변경, 정지, 해제가 차례로 사본에 반영된다")
    void 상태_변경이_반영된다() {
        LocalDateTime until = LocalDateTime.now().plusDays(1).withNano(0);

        apply(state(0, "joined", null, null));
        assertThat(copy()).satisfies(m -> {
            assertThat(m.getUsername()).isEqualTo("joined");
            assertThat(m.getProfileImageUrl()).isNull();
            assertThat(m.isSuspended()).isFalse();
            assertThat(m.isWithdrawn()).isFalse();
        });

        apply(state(1, "renamed", null, null));
        assertThat(copy().getUsername()).isEqualTo("renamed");

        apply(state(2, "renamed", "/uploads/a.png", null));
        assertThat(copy().getProfileImageUrl()).isEqualTo("/uploads/a.png");

        apply(state(3, "renamed", "/uploads/a.png", until));
        assertThat(copy().getSuspendedUntil()).isEqualTo(until);
        assertThat(copy().isSuspended()).isTrue();

        apply(state(4, "renamed", "/uploads/a.png", null));
        assertThat(copy().isSuspended()).isFalse();
    }

    @Test
    @DisplayName("토큰 버전은 처음 만들 때와 새 이벤트를 반영할 때 따라온다")
    void 토큰_버전이_반영된다() {
        apply(MemberEvent.of(ID, 0, "versioned", null, null, 1, false));
        assertThat(copy().getTokenVersion()).isEqualTo(1);

        apply(MemberEvent.of(ID, 1, "versioned", null, null, 2, false));
        assertThat(copy().getTokenVersion()).isEqualTo(2);
    }

    @Test
    @DisplayName("이 앱이 모르는 필드가 더해진 이벤트도 읽는다")
    void 모르는_필드는_무시한다() {
        // 본 앱이 필드를 더하고 먼저 배포되면 옛 DM 앱이 이런 이벤트를 받는다
        MemberEvent event = eventJson.read("""
                {"eventId":"e1","memberId":1,"version":3,"username":"name","withdrawn":false,\
                "occurredAt":"2026-12-30T10:00:00","addedLater":1}""", MemberEvent.class);

        assertThat(event.username()).isEqualTo("name");
    }

    @Test
    @DisplayName("정지 기간이 지나면 이벤트 없이 풀린 것으로 본다")
    void 정지_기간이_지나면_풀린다() {
        apply(state(1, "expired", null, LocalDateTime.now().minusSeconds(1)));

        assertThat(copy().isSuspended()).isFalse();
    }

    @Test
    @DisplayName("같은 이벤트가 두 번 와도 결과가 같고, 늦게 온 옛 이벤트와 같은 버전은 버린다")
    void 중복과_순서_뒤바뀜() {
        MemberEvent newer = state(2, "newer", "/uploads/new.png", null);

        apply(newer);
        apply(newer);
        apply(state(1, "older", null, LocalDateTime.now().plusDays(1)));
        apply(state(2, "sameVer", null, null));

        assertThat(copy()).satisfies(m -> {
            assertThat(m.getUsername()).isEqualTo("newer");
            assertThat(m.getProfileImageUrl()).isEqualTo("/uploads/new.png");
            assertThat(m.isSuspended()).isFalse();
            assertThat(m.getVersion()).isEqualTo(2);
        });
    }

    @Test
    @DisplayName("탈퇴는 버전이 작아도 반영되고 이름과 사진을 비우며, 그 뒤의 이벤트로 되살아나지 않는다")
    void 탈퇴는_항상_이긴다() {
        apply(state(5, "leaver", "/uploads/a.png", LocalDateTime.now().plusDays(1)));

        apply(MemberEvent.withdrawn(ID, 3));
        apply(MemberEvent.withdrawn(ID, 3));
        apply(state(9, "back", "/uploads/b.png", null));

        assertWithdrawn();
    }

    @Test
    @DisplayName("사본보다 탈퇴 이벤트가 먼저 와도 탈퇴 사본을 만들고, 늦게 온 가입은 버린다")
    void 탈퇴가_먼저_온_경우() {
        apply(MemberEvent.withdrawn(ID, 1));
        apply(state(0, "late", null, null));

        assertWithdrawn();
    }

    private void assertWithdrawn() {
        assertThat(copy()).satisfies(m -> {
            assertThat(m.isWithdrawn()).isTrue();
            assertThat(m.getUsername()).isNull();
            assertThat(m.getProfileImageUrl()).isNull();
            assertThat(m.getSuspendedUntil()).isNull();
        });
    }

    private static MemberEvent state(long version, String username, String imageUrl, LocalDateTime suspendedUntil) {
        return MemberEvent.of(ID, version, username, imageUrl, suspendedUntil, 0, false);
    }

    private void apply(MemberEvent event) {
        dmMemberService.apply(event);
    }

    private DmMember copy() {
        return dmMemberRepository.findById(ID).orElseThrow();
    }
}
