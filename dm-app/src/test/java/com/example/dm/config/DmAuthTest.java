package com.example.dm.config;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.dm.entity.DmMember;
import com.example.dm.service.DmMemberService;
import com.example.dm.support.TestMembers;
import com.example.messages.auth.AuthCookies;
import com.example.messages.member.MemberEvent;
import io.jsonwebtoken.Jwts;
import jakarta.servlet.http.Cookie;
import java.security.KeyPair;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/** DM 앱의 로그인 확인. 토큰 검증에 더해 요청한 본인의 사본으로 정지와 탈퇴를 막는다 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class DmAuthTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestMembers testMembers;

    @Autowired
    private DmMemberService dmMemberService;

    @Test
    @DisplayName("토큰이 없으면 모든 채팅 API가 401")
    void 토큰이_없으면_401() throws Exception {
        for (MockHttpServletRequestBuilder request : List.of(
                get("/api/chats"), get("/api/chats/unread-count"), post("/api/chats/with/1"),
                get("/api/chats/1"), get("/api/chats/1/messages"), post("/api/chats/1/messages"),
                post("/api/chats/1/read"), put("/api/chats/messages/1"), delete("/api/chats/messages/1"))) {
            mockMvc.perform(request)
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().exists("X-Request-Id"))
                    .andExpect(jsonPath("$.message").value("로그인이 필요합니다."));
        }
    }

    @Test
    @DisplayName("다른 키로 서명했거나, 만료됐거나, 형식이 깨진 토큰은 401")
    void 위조되거나_만료된_토큰은_401() throws Exception {
        DmMember me = testMembers.create("me");
        KeyPair other = Jwts.SIG.RS256.keyPair().build();
        String forged = Jwts.builder()
                .subject("me")
                .claim("userId", me.getId())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(other.getPrivate(), Jwts.SIG.RS256)
                .compact();

        for (Cookie cookie : List.of(
                new Cookie(AuthCookies.ACCESS, forged),
                testMembers.cookie(me.getId(), "me", Duration.ofMinutes(-1)),
                new Cookie(AuthCookies.ACCESS, "not-a-token"))) {
            mockMvc.perform(get("/api/chats").cookie(cookie))
                    .andExpect(status().isUnauthorized());
        }
        mockMvc.perform(get("/api/chats").cookie(testMembers.cookie(me))).andExpect(status().isOk());
    }

    @Test
    @DisplayName("탈퇴한 본인은 토큰이 남아 있어도 401")
    void 탈퇴한_본인은_401() throws Exception {
        DmMember me = testMembers.create("me");
        Cookie cookie = testMembers.cookie(me);
        dmMemberService.apply(MemberEvent.withdrawn(me.getId(), 1));

        mockMvc.perform(get("/api/chats").cookie(cookie))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("로그인이 필요합니다."));
    }

    @Test
    @DisplayName("정지된 본인은 토큰이 남아 있어도 403, 정지 기간이 지나면 다시 된다")
    void 정지된_본인은_403() throws Exception {
        DmMember me = testMembers.create("me");
        Cookie cookie = testMembers.cookie(me);
        dmMemberService.apply(MemberEvent.of(me.getId(), 1, "me", null, LocalDateTime.now().plusDays(1), 0, false));

        mockMvc.perform(get("/api/chats").cookie(cookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("현재 이용이 정지된 계정입니다."));

        dmMemberService.apply(MemberEvent.of(me.getId(), 2, "me", null, LocalDateTime.now().minusSeconds(1), 0, false));
        mockMvc.perform(get("/api/chats").cookie(cookie)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("사본보다 낮은 버전의 토큰은 401, 같거나 높은 토큰은 통과")
    void 낮은_버전의_토큰은_401() throws Exception {
        DmMember me = testMembers.create("me");
        Cookie issuedBefore = testMembers.cookie(me);
        dmMemberService.apply(MemberEvent.of(me.getId(), 1, "me", null, null, 2, false));

        for (Cookie old : List.of(issuedBefore, testMembers.cookie(me, 1))) {
            mockMvc.perform(get("/api/chats").cookie(old))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.message").value("로그인이 필요합니다."));
        }
        // 방금 새로 받은 토큰은 늦게 따라오는 사본보다 높을 수 있다
        for (long version : new long[]{2, 3}) {
            mockMvc.perform(get("/api/chats").cookie(testMembers.cookie(me, version))).andExpect(status().isOk());
        }
    }

    @Test
    @DisplayName("본인 사본이 아직 없으면 통과시키지 않고 503")
    void 본인_사본이_없으면_503() throws Exception {
        mockMvc.perform(get("/api/chats").cookie(testMembers.cookie(999_999L, "new", Duration.ofMinutes(1))))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("잠시 후 다시 시도해 주세요."));
    }
}
