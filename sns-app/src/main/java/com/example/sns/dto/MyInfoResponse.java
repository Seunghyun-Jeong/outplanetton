package com.example.sns.dto;

import com.example.sns.config.MyUserDetails;

public record MyInfoResponse(Long id, String username, String role) {

    public static MyInfoResponse from(MyUserDetails user) {
        return new MyInfoResponse(user.getUserId(), user.getUsername(), user.getRole());
    }
}
