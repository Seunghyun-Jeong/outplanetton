package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sns.entity.User;
import com.example.sns.support.TestPosts;
import com.example.sns.support.TestUsers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

/**
 * 프로필 게시글 테스트.
 *
 * 프로필은 그 사람의 글을 전부 그리지 않고 12장(한 줄 3장씩 4줄)만 그린 뒤, 끝에 닿으면 이어 받는다.
 * 게시물 수는 목록 길이가 아니라 따로 센 전체 수여야 하고, 글이 늘어도 프로필을 여는 쿼리 수는 같아야 한다.
 */
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=WARN"
})
@AutoConfigureMockMvc
@Transactional
class ProfilePageTest {

    private static final Pattern CARD = Pattern.compile("<div[^>]*class=\"post-summary\"[^>]*>");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private TestUsers testUsers;

    @Autowired
    private TestPosts testPosts;

    @Test
    @DisplayName("프로필은 12장만 그리고 게시물 수는 전체를 세며, data-next로 그 사람의 글만 이어 받는다")
    void 열두_장씩_이어_받는다() throws Exception {
        User writer = testUsers.create("writer");
        User other = testUsers.create("other");
        writePosts(writer, 15);
        writePosts(other, 5);

        String profile = mockMvc.perform(get("/profile/{id}", writer.getId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        Matcher cursor = Pattern.compile("data-next=\"([^\"]+)\"").matcher(profile);
        assertThat(cursor.find()).isTrue();

        String next = mockMvc.perform(get("/feed?author=" + writer.getId() + "&" + cursor.group(1).replace("&amp;", "&")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(CARD.matcher(profile).results().count()).isEqualTo(12);
        assertThat(profile).contains("<b>15</b> 게시물");
        assertThat(CARD.matcher(next).results().count()).isEqualTo(3);
        assertThat(next).doesNotContain("other").doesNotContain("data-next=");
    }

    @Test
    @DisplayName("피드와 프로필의 글 사진, 프로필 사진은 사진 호스트 주소다")
    void 사진_주소는_사진_호스트() throws Exception {
        User writer = testUsers.create("writer");
        writer.setProfileImageUrl("/uploads/me.png");
        writePosts(writer, 1);

        String main = mockMvc.perform(get("/")).andReturn().getResponse().getContentAsString();
        String next = mockMvc.perform(get("/feed")).andReturn().getResponse().getContentAsString();
        String profile = mockMvc.perform(get("/profile/{id}", writer.getId()))
                .andReturn().getResponse().getContentAsString();

        assertThat(List.of(main, next)).allSatisfy(html -> assertThat(html)
                .contains("src=\"http://img.test/uploads/test.png\"")
                .doesNotContain("src=\"/uploads/"));
        assertThat(profile)
                .contains("src=\"http://img.test/uploads/test.png\"", "src=\"http://img.test/uploads/me.png\"")
                .doesNotContain("src=\"/uploads/");
    }

    @Test
    @DisplayName("닉네임 수정의 검사 값은 가입 화면의 아이디 규칙과 같다")
    void 닉네임_검사는_가입_규칙을_쓴다() throws Exception {
        User writer = testUsers.create("writer");

        JsonNode signup = new ObjectMapper().readTree(mockMvc.perform(get("/api/users/signup-rules"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).path("username");
        String profile = mockMvc.perform(get("/profile/{id}", writer.getId()).cookie(testUsers.cookie(writer)))
                .andReturn().getResponse().getContentAsString();

        for (String name : List.of("min", "max", "regex")) {
            assertThat(HtmlUtils.htmlUnescape(attribute(profile, "nicknameInput", "data-" + name)))
                    .as(name).isEqualTo(signup.path(name).asText());
        }
    }

    private static String attribute(String html, String inputId, String name) {
        Matcher tag = Pattern.compile("<input[^>]*id=\"" + inputId + "\"[^>]*>").matcher(html);
        assertThat(tag.find()).as(inputId).isTrue();
        Matcher value = Pattern.compile(name + "=\"([^\"]*)\"").matcher(tag.group());
        assertThat(value.find()).as(inputId + " " + name).isTrue();
        return value.group(1);
    }

    @Test
    @DisplayName("글이 늘어도 프로필을 여는 쿼리 수가 같다")
    void 글_수와_관계없이_쿼리_수가_같다() throws Exception {
        long few = countProfileQueries("few", 13);
        long many = countProfileQueries("many", 60);

        assertThat(many)
                .as("글 13개일 때 %d회, 60개일 때 %d회", few, many)
                .isEqualTo(few);
    }

    private long countProfileQueries(String username, int postCount) throws Exception {
        User writer = testUsers.create(username);
        writePosts(writer, postCount);
        entityManager.flush();
        entityManager.clear();

        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        mockMvc.perform(get("/profile/{id}", writer.getId())).andExpect(status().isOk());
        return statistics.getPrepareStatementCount();
    }

    private void writePosts(User author, int count) {
        LocalDateTime base = LocalDateTime.now().minusDays(1);
        for (int i = 0; i < count; i++) {
            testPosts.create(author, author.getUsername() + " " + i, base.plusMinutes(i));
        }
    }
}
