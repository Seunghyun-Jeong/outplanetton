package com.example.sns.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {
    private final JwtAuthFilter jwtAuthFilter;
    private final JwtAuthEntryPoint jwtAuthEntryPoint;
    private final JwtAccessDeniedHandler jwtAccessDeniedHandler;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .authorizeHttpRequests(auth -> auth
                        // 누구나 접근: 회원가입/로그인/로그아웃, 정적 리소스
                        .requestMatchers("/css/**", "/js/**", "/uploads/**").permitAll()
                        .requestMatchers("/api/users/signup", "/api/users/signup-rules", "/api/users/login",
                                "/api/users/logout").permitAll()
                        // 관리 포트(management.server.port)의 메트릭. 로그인 쿠키가 없는 Prometheus가 긁는다.
                        // 관리 포트는 같은 필터 체인을 타므로 여기서 열어 둔다. 서비스 포트에는 이 경로가 없다(404)
                        .requestMatchers("/actuator/health", "/actuator/prometheus").permitAll()
                        // 비로그인도 배지를 0으로 받아야 하므로 열어둔다 (컨트롤러에서 0 반환)
                        .requestMatchers("/api/notifications/unread-count").permitAll()
                        // 관리자 전용
                        // 페이지(/admin/**)까지 여기서 선언한다. 컨트롤러마다 권한을 검사하면
                        // 관리자 페이지를 새로 만들 때 빠뜨려도 아무도 모르는 채로 열린다.
                        .requestMatchers("/admin/**").hasAuthority("ADMIN")
                        .requestMatchers("/api/users/suspend/**", "/api/users/unsuspend/**").hasAuthority("ADMIN")
                        .requestMatchers("/api/reports/**").hasAuthority("ADMIN")
                        // 로그인 필요: 유저 신고
                        .requestMatchers(HttpMethod.POST, "/api/users/*/report").authenticated()
                        // 로그인 필요: 게시글/댓글/좋아요 쓰기, 내 좋아요 여부 조회
                        .requestMatchers(HttpMethod.POST, "/api/posts", "/api/posts/**").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/posts/**").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/posts/**").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/posts/*/like/me", "/api/posts/*/comments/*/like/me").authenticated()
                        // 내 저장 목록. /feed가 아니라 /api/ 아래에 둬야 비로그인이 홈으로 리다이렉트되지 않고 401을 받는다
                        .requestMatchers(HttpMethod.GET, "/api/posts/bookmarks").authenticated()
                        // 인증이 필요해야 JwtAuthFilter의 갱신 결과가 204와 401로 드러난다(AuthController)
                        .requestMatchers("/api/auth/refresh").authenticated()
                        // 로그인 필요: 팔로우와 취소, 알림, 내 계정 관리
                        .requestMatchers(HttpMethod.PUT, "/api/users/*/follow").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/users/*/follow").authenticated()
                        // 로그인 필요: 차단, 해제, 내 차단 목록
                        .requestMatchers(HttpMethod.PUT, "/api/users/*/block").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/users/*/block").authenticated()
                        .requestMatchers("/api/users/me/blocks").authenticated()
                        .requestMatchers("/api/notifications/**").authenticated()
                        .requestMatchers("/ws").authenticated()
                        .requestMatchers("/api/users/me").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/users/username").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/users/password").authenticated()
                        .requestMatchers("/password").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/users/profile-image").authenticated()
                        // 그 외(피드/프로필/검색 등 읽기, SSR 페이지)는 공개 — 페이지 리다이렉트는 ViewController가 처리
                        .anyRequest().permitAll()
                )
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(jwtAuthEntryPoint)
                        .accessDeniedHandler(jwtAccessDeniedHandler))
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
