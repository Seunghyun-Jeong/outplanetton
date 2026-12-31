package com.example.sns.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class UserLoginRequest {
    // 비밀번호가 없으면 있는 아이디만 비교에서 예외가 나(400) 없는 아이디(401)와 구분된다
    @NotBlank(message = "아이디와 비밀번호를 모두 입력해주세요.")
    private String username;

    @NotBlank(message = "아이디와 비밀번호를 모두 입력해주세요.")
    private String password;

    /** 탈퇴 유예 중인 계정이면 탈퇴를 취소하고 로그인한다 */
    private boolean cancelWithdrawal;
}
