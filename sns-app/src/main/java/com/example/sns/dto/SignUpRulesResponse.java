package com.example.sns.dto;

import java.util.List;

/** React 가입 화면의 검사와 안내. 값은 모두 UserSignUpRequest의 상수라 여기에 따로 적지 않는다 */
public record SignUpRulesResponse(UsernameRule username, List<UserSignUpRequest.PasswordCondition> passwordConditions) {

    public static final SignUpRulesResponse CURRENT = new SignUpRulesResponse(new UsernameRule(
            UserSignUpRequest.USERNAME_MIN_LENGTH,
            UserSignUpRequest.USERNAME_MAX_LENGTH,
            UserSignUpRequest.USERNAME_REGEX,
            UserSignUpRequest.USERNAME_HINT,
            UserSignUpRequest.USERNAME_LENGTH_MESSAGE,
            UserSignUpRequest.USERNAME_CHARACTER_MESSAGE),
            UserSignUpRequest.PASSWORD_CONDITIONS);

    public record UsernameRule(int min, int max, String regex, String hint, String lengthMessage,
            String patternMessage) {
    }
}
