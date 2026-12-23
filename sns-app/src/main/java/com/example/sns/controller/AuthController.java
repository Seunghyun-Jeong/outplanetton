package com.example.sns.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AuthController {

    /**
     * DM 앱에서 401을 받은 브라우저가 부른다. 갱신은 JwtAuthFilter가 이미 하므로, 인증이 필요한 주소라
     * 여기까지 왔으면 새 쿠키가 응답에 실렸거나 액세스 토큰이 아직 유효한 것이다.
     */
    @PostMapping("/api/auth/refresh")
    public ResponseEntity<Void> refresh() {
        return ResponseEntity.noContent().build();
    }
}
