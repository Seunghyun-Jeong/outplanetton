package com.example.sns.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

// 비밀번호가 로그에 찍히지 않게 toString을 만들지 않는다
@Getter
@Setter
public class UserPasswordRequest {
    @NotBlank(message = "현재 비밀번호를 입력해주세요.")
    private String currentPassword;

    @NotNull(message = "새 비밀번호를 입력해주세요.")
    @Size(min = UserSignUpRequest.PASSWORD_MIN_LENGTH, max = UserSignUpRequest.PASSWORD_MAX_LENGTH,
            message = UserSignUpRequest.PASSWORD_LENGTH_MESSAGE)
    @Pattern(regexp = UserSignUpRequest.PASSWORD_REGEX, message = UserSignUpRequest.PASSWORD_CHARACTER_MESSAGE)
    private String newPassword;
}
