package com.example.sns.dto;

import com.example.sns.config.MyUserDetails;
import com.example.sns.entity.User;

/** withdrawalGraceDays는 React 헤더의 회원탈퇴 확인창 문구에 쓴다 */
public record MyInfoResponse(Long id, String username, String role, long withdrawalGraceDays) {

    public static MyInfoResponse from(MyUserDetails user) {
        return new MyInfoResponse(user.getUserId(), user.getUsername(), user.getRole(),
                User.WITHDRAWAL_GRACE_PERIOD.toDays());
    }
}
