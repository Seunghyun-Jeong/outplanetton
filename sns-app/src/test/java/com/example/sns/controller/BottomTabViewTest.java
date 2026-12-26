package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sns.entity.User;
import com.example.sns.service.HashtagService;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import jakarta.servlet.http.Cookie;
import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 하단 탭과 검색 탭 화면. 후보와 페이징은 서비스 테스트가 본다 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class BottomTabViewTest {

    private static final Pattern TAB_LINK = Pattern.compile("<a[^>]*class=\"feed-tab[^\"]*\"[^>]*>");
    private static final Pattern TAB_NAME = Pattern.compile("data-tab=\"(\\w+)\"");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    @Autowired
    private HashtagService hashtagService;

    @Test
    @DisplayName("로그인하면 홈, 검색, 팔로잉 탭이 있고 연 탭만 활성 표시다")
    void 로그인_하단_탭() throws Exception {
        Cookie cookie = testUsers.cookie(testUsers.create("viewer"));

        for (String tab : List.of("all", "search", "following")) {
            String page = page("/?tab=" + tab, cookie);

            assertThat(tabs(page)).containsExactly("all", "search", "following");
            assertThat(activeTabs(page)).containsExactly(tab);
            assertThat(page).contains("aria-label=\"홈\"", "aria-label=\"검색\"", "aria-label=\"팔로잉\"")
                    .doesNotContain("data-tab=\"recommend\"");
        }
    }

    @Test
    @DisplayName("비로그인은 홈과 검색 탭만 있고, 팔로잉 주소는 홈이다")
    void 비로그인_하단_탭() throws Exception {
        String page = page("/?tab=following", null);

        assertThat(tabs(page)).containsExactly("all", "search");
        assertThat(activeTabs(page)).containsExactly("all");
        assertThat(activeTabs(page("/?tab=search", null))).containsExactly("search");
    }

    @Test
    @DisplayName("프로필과 해시태그 화면에도 하단 탭이 있고 활성 탭은 없다")
    void 프로필과_해시태그_화면() throws Exception {
        User writer = testUsers.create("writer");
        Cookie cookie = testUsers.cookie(testUsers.create("viewer"));

        String profile = page("/profile/" + writer.getId(), cookie);
        String tagged = page("/?tag=spring", cookie);

        for (String page : List.of(profile, tagged)) {
            assertThat(tabs(page)).containsExactly("all", "search", "following");
            assertThat(activeTabs(page)).isEmpty();
        }
        assertThat(tagged).contains("홈으로").doesNotContain("전체 피드로", "id=\"searchInput\"");
    }

    @Test
    @DisplayName("DM 화면에는 하단 탭이 없고 헤더에 검색창이 없다")
    void DM_화면() throws Exception {
        String page = page("/chat", testUsers.cookie(testUsers.create("viewer")));

        assertThat(tabs(page)).isEmpty();
        assertThat(page).doesNotContain("searchInput", "search.js");
    }

    @Test
    @DisplayName("검색어가 든 주소로 열면 입력칸에 검색어가 있고 맞는 태그의 글이 그려진다")
    void 검색어가_든_주소() throws Exception {
        User writer = testUsers.create("writer");
        hashtagService.syncTags(testPosts.create(writer, "#spring 맞는 글", LocalDateTime.now()));
        testPosts.create(writer, "태그 없는 글", LocalDateTime.now());

        String page = page("/?tab=search&q=spr", null);

        assertThat(page).containsPattern("id=\"searchInput\"[^>]*value=\"spr\"")
                .contains("맞는 글").doesNotContain("태그 없는 글");
    }

    @Test
    @DisplayName("검색 탭은 새 글이 있다고 답하지 않는다")
    void 검색_탭은_새_글_없음() throws Exception {
        testPosts.create(testUsers.create("writer"));

        mockMvc.perform(get("/api/feed/new").param("tab", "search"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasNew").value(false));
    }

    @Test
    @DisplayName("음수 position은 400이다")
    void 음수_position은_400() throws Exception {
        Cookie cookie = testUsers.cookie(testUsers.create("viewer"));

        mockMvc.perform(get("/feed").param("tab", "search").param("list", "x").param("position", "-1")
                        .cookie(cookie))
                .andExpect(status().isBadRequest());
    }

    private String page(String url, Cookie cookie) throws Exception {
        var request = get(url);
        if (cookie != null) {
            request.cookie(cookie);
        }
        return mockMvc.perform(request)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private List<String> tabs(String page) {
        return TAB_LINK.matcher(page).results().map(link -> nameOf(link.group())).toList();
    }

    private List<String> activeTabs(String page) {
        return TAB_LINK.matcher(page).results()
                .map(link -> link.group())
                .filter(link -> link.contains("aria-current=\"page\""))
                .map(this::nameOf)
                .toList();
    }

    private String nameOf(String link) {
        var matcher = TAB_NAME.matcher(link);
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }
}
