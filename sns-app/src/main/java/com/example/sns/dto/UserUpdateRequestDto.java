package com.example.sns.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class UserUpdateRequestDto {
    @Size(min = UserSignUpRequest.USERNAME_MIN_LENGTH, max = UserSignUpRequest.USERNAME_MAX_LENGTH,
            message = UserSignUpRequest.USERNAME_LENGTH_MESSAGE)
    @Pattern(regexp = UserSignUpRequest.USERNAME_REGEX, message = UserSignUpRequest.USERNAME_CHARACTER_MESSAGE)
    private String username;
}
