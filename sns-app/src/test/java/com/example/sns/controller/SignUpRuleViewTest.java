package com.example.sns.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sns.dto.UserSignUpRequest;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.HtmlUtils;

/**
 * 가입 화면의 검사가 서버 가입 규칙과 같은지 확인한다.
 *
 * 정규식을 자바로 다시 돌리면 브라우저가 다르게 해석하는 것을 놓치므로,
 * 그려진 화면의 규칙 값을 화면이 쓰는 authForm.js에 그대로 넣어 node로 판정한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SignUpRuleViewTest {

    private static final List<String> USERNAMES = List.of(
            "", "abc", "abcd", "abcdefghij", "abcdefghijk", "1234", "1234567890", "a123",
            "ab..cd", "ab__cd", "ab._cd", "ab.cd", "ab_cd", ".abcd", "abcd.", "_abcd", "abcd_",
            "Abcd", "abcD", "ab cd", "ab-cd", "아이디다");

    private static final List<String> PASSWORDS = List.of(
            "", "Abcd12!", "Abcd123!", "Abcdefgh1234!@#", "Abcdefgh1234!@#$",
            "abcd123!", "ABCD123!", "Abcdefg!", "Abcd1234", "Abcd123?", "Abcd123-", "Abcd123_", "Abcd 12+",
            "가Abcd12!");

    private static final String NODE_SCRIPT = """
            const fs = require('node:fs');
            const vm = require('node:vm');
            const context = { window: {} };
            vm.runInNewContext(fs.readFileSync(process.argv[1], 'utf8'), context);
            const { usernameError, passwordStates } = context.window.authForm;
            const input = JSON.parse(fs.readFileSync(0, 'utf8'));
            process.stdout.write(JSON.stringify({
              username: input.usernames.map(v => usernameError(v, input.rule) === null),
              password: input.passwords.map(v => passwordStates(v, input.conditions).every(Boolean))
            }));
            """;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private Validator validator;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("가입 화면의 아이디와 비밀번호 판정이 서버 검증과 같다")
    void 화면_판정과_서버_판정이_같다() throws Exception {
        String html = signupPage();

        Map<String, String> rule = dataAttributes(tag(html, "<input[^>]*id=\"username\"[^>]*>"));
        List<String> conditions = Pattern.compile("<li[^>]*data-regex=\"[^\"]*\"[^>]*>").matcher(html).results()
                .map(result -> dataAttributes(result.group()).get("regex"))
                .toList();
        assertThat(conditions).hasSize(5);

        Map<String, List<Boolean>> screen = judgeByScreen(Map.of(
                "rule", rule, "conditions", conditions, "usernames", USERNAMES, "passwords", PASSWORDS));

        assertThat(rejectedByScreen(USERNAMES, screen.get("username")))
                .isEqualTo(USERNAMES.stream().filter(value -> !valid("username", value)).toList());
        assertThat(rejectedByScreen(PASSWORDS, screen.get("password")))
                .isEqualTo(PASSWORDS.stream().filter(value -> !valid("password", value)).toList());
    }

    @Test
    @DisplayName("가입 화면에 비밀번호 길이와 허용하는 특수문자를 안내한다")
    void 비밀번호_규칙을_안내한다() throws Exception {
        assertThat(HtmlUtils.htmlUnescape(signupPage()))
                .contains("8~15자", "대문자", "소문자", "숫자", "특수문자 !@#$%^&*()_+")
                .contains("4~10자");
    }

    private String signupPage() throws Exception {
        return mockMvc.perform(get("/signup"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private boolean valid(String property, String value) {
        return validator.validateValue(UserSignUpRequest.class, property, value).isEmpty();
    }

    private static List<String> rejectedByScreen(List<String> values, List<Boolean> accepted) {
        return java.util.stream.IntStream.range(0, values.size())
                .filter(i -> !accepted.get(i))
                .mapToObj(values::get)
                .toList();
    }

    private static String tag(String html, String regex) {
        Matcher matcher = Pattern.compile(regex).matcher(html);
        assertThat(matcher.find()).as(regex).isTrue();
        return matcher.group();
    }

    /** data-length-message="..."를 브라우저의 dataset과 같은 이름(lengthMessage)으로 읽는다 */
    private static Map<String, String> dataAttributes(String tag) {
        Map<String, String> attributes = new LinkedHashMap<>();
        Matcher matcher = Pattern.compile("data-([a-z-]+)=\"([^\"]*)\"").matcher(tag);
        while (matcher.find()) {
            String name = Pattern.compile("-([a-z])").matcher(matcher.group(1))
                    .replaceAll(result -> result.group(1).toUpperCase());
            attributes.put(name, HtmlUtils.htmlUnescape(matcher.group(2)));
        }
        return attributes;
    }

    private Map<String, List<Boolean>> judgeByScreen(Map<String, Object> input)
            throws IOException, InterruptedException {
        String script = new ClassPathResource("static/js/authForm.js").getFile().getAbsolutePath();
        Process node = new ProcessBuilder("node", "-e", NODE_SCRIPT, script)
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        try (var stdin = node.getOutputStream()) {
            stdin.write(objectMapper.writeValueAsBytes(input));
        }
        byte[] output = node.getInputStream().readAllBytes();
        assertThat(node.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(node.exitValue()).isZero();
        return objectMapper.readValue(output, new TypeReference<>() {
        });
    }
}
