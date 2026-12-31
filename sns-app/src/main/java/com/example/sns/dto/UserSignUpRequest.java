package com.example.sns.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** 가입 규칙의 주인. 가입 화면과 닉네임 변경도 여기 상수를 가져다 검사하고 안내한다 */
@Getter
@Setter
@NoArgsConstructor
public class UserSignUpRequest {
    public static final int USERNAME_MIN_LENGTH = 4;
    /** DB의 username 컬럼 길이(10)와 맞춘다 */
    public static final int USERNAME_MAX_LENGTH = 10;
    public static final String USERNAME_REGEX = "^(?![0-9]+$)(?!.*[_.]{2})(?!^[._])(?!.*[._]$)[a-z0-9._]+$";
    public static final String USERNAME_HINT =
            "영문 소문자, 숫자, 마침표(.), 밑줄(_) " + USERNAME_MIN_LENGTH + "~" + USERNAME_MAX_LENGTH + "자";
    // 화면마다 "아이디", "닉네임"으로 부르는 말이 달라 주어는 뺀다
    public static final String USERNAME_LENGTH_RULE =
            USERNAME_MIN_LENGTH + "자 이상 " + USERNAME_MAX_LENGTH + "자 이하여야 합니다.";
    public static final String USERNAME_CHARACTER_RULE =
            "영문 소문자, 숫자, 마침표(.), 밑줄(_)만 됩니다. 숫자만, 기호 연속, 맨 앞뒤 기호는 안 됩니다.";
    public static final String USERNAME_LENGTH_MESSAGE = "아이디는 " + USERNAME_LENGTH_RULE;
    public static final String USERNAME_CHARACTER_MESSAGE = "아이디는 " + USERNAME_CHARACTER_RULE;

    public static final int PASSWORD_MIN_LENGTH = 8;
    public static final int PASSWORD_MAX_LENGTH = 15;
    private static final String PASSWORD_LOWERCASE = "[a-z]";
    private static final String PASSWORD_UPPERCASE = "[A-Z]";
    private static final String PASSWORD_DIGIT = "\\d";
    private static final String PASSWORD_SPECIAL_CHARACTERS = "!@#$%^&*()_+";
    private static final String PASSWORD_SPECIAL = "[" + PASSWORD_SPECIAL_CHARACTERS + "]";

    /** 화면에 그리는 비밀번호 조건. 서버 검증(@Size, @Pattern)과 같은 값으로 만든다 */
    public static final List<PasswordCondition> PASSWORD_CONDITIONS = List.of(
            new PasswordCondition(PASSWORD_MIN_LENGTH + "~" + PASSWORD_MAX_LENGTH + "자",
                    "^.{" + PASSWORD_MIN_LENGTH + "," + PASSWORD_MAX_LENGTH + "}$"),
            new PasswordCondition("대문자", PASSWORD_UPPERCASE),
            new PasswordCondition("소문자", PASSWORD_LOWERCASE),
            new PasswordCondition("숫자", PASSWORD_DIGIT),
            new PasswordCondition("특수문자 " + PASSWORD_SPECIAL_CHARACTERS, PASSWORD_SPECIAL));

    public record PasswordCondition(String label, String regex) {
    }

    public static final String PASSWORD_REGEX = "^(?=.*" + PASSWORD_LOWERCASE + ")(?=.*" + PASSWORD_UPPERCASE
            + ")(?=.*" + PASSWORD_DIGIT + ")(?=.*" + PASSWORD_SPECIAL + ").+$";
    public static final String PASSWORD_LENGTH_MESSAGE =
            "비밀번호는 " + PASSWORD_MIN_LENGTH + "자 이상 " + PASSWORD_MAX_LENGTH + "자 이하여야 합니다.";
    public static final String PASSWORD_CHARACTER_MESSAGE = "비밀번호는 영문 대문자, 소문자, 숫자, 특수문자를 모두 포함해야 합니다.";

    public static final String USERNAME_REQUIRED_MESSAGE = "아이디를 입력해주세요.";
    public static final String PASSWORD_REQUIRED_MESSAGE = "비밀번호를 입력해주세요.";

    // @NotBlank면 빈 문자열이 @Size, @Pattern에도 함께 걸려 어느 문구가 나갈지 일정하지 않다
    @NotNull(message = USERNAME_REQUIRED_MESSAGE)
    @Size(min = USERNAME_MIN_LENGTH, max = USERNAME_MAX_LENGTH, message = USERNAME_LENGTH_MESSAGE)
    @Pattern(regexp = USERNAME_REGEX, message = USERNAME_CHARACTER_MESSAGE)
    private String username;

    @NotNull(message = PASSWORD_REQUIRED_MESSAGE)
    @Size(min = PASSWORD_MIN_LENGTH, max = PASSWORD_MAX_LENGTH, message = PASSWORD_LENGTH_MESSAGE)
    @Pattern(regexp = PASSWORD_REGEX, message = PASSWORD_CHARACTER_MESSAGE)
    private String password;
}
