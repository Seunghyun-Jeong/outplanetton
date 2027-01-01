package com.example.sns.controller;

import com.example.sns.config.AuthTokenIssuer;
import com.example.sns.config.ClientIpResolver;
import com.example.sns.config.MyUserDetails;
import com.example.sns.dto.MyInfoResponse;
import com.example.sns.dto.SignUpRulesResponse;
import com.example.sns.dto.UserLoginRequest;
import com.example.sns.dto.UserPasswordRequest;
import com.example.sns.dto.UserSignUpRequest;
import com.example.sns.dto.UserUpdateRequestDto;
import com.example.sns.entity.LoginHistory;
import com.example.sns.entity.User;
import com.example.sns.exception.InvalidFieldException;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.LoginAttemptLimiter;
import com.example.sns.service.LoginHistoryService;
import com.example.sns.service.RefreshTokenService;
import com.example.sns.service.UserService;
import com.example.sns.util.DateTimeDisplay;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {
    private final UserService userService;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthTokenIssuer authTokenIssuer;
    private final RefreshTokenService refreshTokenService;
    private final LoginHistoryService loginHistoryService;
    private final ClientIpResolver clientIpResolver;
    private final LoginAttemptLimiter loginAttemptLimiter;

    // 없는 아이디도 해시를 한 번 비교해, 응답 시간으로 가입 여부를 알 수 없게 한다
    private String unknownUserHash;

    @PostConstruct
    void encodeUnknownUserHash() {
        unknownUserHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    @GetMapping("/me")
    public MyInfoResponse me(@AuthenticationPrincipal MyUserDetails user) {
        return MyInfoResponse.from(user);
    }

    @GetMapping("/signup-rules")
    public SignUpRulesResponse signUpRules() {
        return SignUpRulesResponse.CURRENT;
    }

    @PostMapping("/signup")
    public ResponseEntity<Map<String, String>> signUp(@ModelAttribute @Valid UserSignUpRequest request) {
        userService.signup(request);

        return ResponseEntity.ok(Map.of(
                "message", "회원가입이 완료되었습니다.",
                "redirectUrl", "/login"
        ));
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@Valid @RequestBody UserLoginRequest request,
            HttpServletRequest httpRequest, HttpServletResponse response) {
        String ip = clientIpResolver.resolve(httpRequest);
        String username = loginKey(request.getUsername());
        Optional<User> userOpt = userRepository.findByUsername(username)
                .filter(found -> loginKey(found.getUsername()).equals(username));
        Long userId = userOpt.map(User::getId).orElse(null);

        LoginAttemptLimiter.Attempt attempt = loginAttemptLimiter.start(username, ip);
        if (attempt.blocked()) {
            return tooManyAttempts(attempt, userId, ip);
        }

        boolean passwordMatches = passwordEncoder.matches(request.getPassword(),
                userOpt.map(User::getPassword).orElse(unknownUserHash));
        if (userOpt.isEmpty() || !passwordMatches) {
            recordFailure(attempt, userId,
                    userOpt.isPresent() ? LoginHistory.Result.WRONG_PASSWORD : LoginHistory.Result.UNKNOWN_USERNAME, ip);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "아이디 또는 비밀번호를 잘못 입력하셨습니다."));
        }
        loginAttemptLimiter.succeed(attempt);
        User user = userOpt.get();

        if (user.isSuspended()) {
            loginHistoryService.record(user.getId(), LoginHistory.Result.SUSPENDED, ip);
            return  ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "로그인 하려는 계정은 현재 정지되었습니다. \n이용 정지 종료: " + DateTimeDisplay.minutes(user.getSuspendedUntil())));
        }

        if (user.isWithdrawalPending()) {
            if (!request.isCancelWithdrawal()) {
                loginHistoryService.record(user.getId(), LoginHistory.Result.WITHDRAWAL_PENDING, ip);
                return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                        "message", "탈퇴를 요청한 계정입니다. " + DateTimeDisplay.date(user.scheduledDeletionAt())
                                + " 이후 완전히 삭제됩니다. \n탈퇴를 취소하고 로그인하시겠습니까?",
                        "withdrawalPending", true));
            }
            user = userService.cancelWithdrawal(user.getId());
        }

        authTokenIssuer.issueLogin(user, response);
        // 토큰 발급이 실패하면 성공이 아니므로 발급 뒤에 남긴다
        loginHistoryService.record(user.getId(), LoginHistory.Result.SUCCESS, ip);

        return ResponseEntity.ok(Map.of(
                "message", "로그인 성공"
        ));
    }

    @PutMapping("/password")
    public ResponseEntity<Map<String, String>> changePassword(@Valid @RequestBody UserPasswordRequest request,
            @AuthenticationPrincipal MyUserDetails user, HttpServletRequest httpRequest, HttpServletResponse response) {
        String ip = clientIpResolver.resolve(httpRequest);
        // 탈취한 세션으로 현재 비밀번호를 대입해 보지 못하게, 로그인과 같은 횟수로 센다
        LoginAttemptLimiter.Attempt attempt = loginAttemptLimiter.start(loginKey(user.getUsername()), ip);
        if (attempt.blocked()) {
            return tooManyAttempts(attempt, user.getUserId(), ip);
        }
        if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPassword())) {
            recordFailure(attempt, user.getUserId(), LoginHistory.Result.WRONG_PASSWORD, ip);
            throw new InvalidFieldException("currentPassword", "현재 비밀번호가 일치하지 않습니다.");
        }
        loginAttemptLimiter.succeed(attempt);
        if (request.getNewPassword().equals(request.getCurrentPassword())) {
            throw new InvalidFieldException("newPassword", "현재 비밀번호와 다르게 입력해 주세요.");
        }

        User changed = userService.changePassword(user.getUserId(), user.getPassword(), request.getNewPassword());
        authTokenIssuer.issueLogin(changed, response);

        return ResponseEntity.ok(Map.of("message", "비밀번호를 변경했습니다."));
    }

    // MySQL은 alice, Alice, alicé를 같은 회원으로 찾는다. 표기를 통일하지 않으면 표기를 바꿔 시도 제한을 피하거나
    // 막히는 시점으로 아이디가 있는지 알아낼 수 있다
    private static String loginKey(String username) {
        return username.toLowerCase(Locale.ROOT);
    }

    private ResponseEntity<Map<String, String>> tooManyAttempts(LoginAttemptLimiter.Attempt attempt, Long userId,
            String ip) {
        // 막힌 요청은 해시 비교가 없어 빠르게 반복할 수 있다. 다 남기면 이력 테이블이 공격자 마음대로 커진다
        if (attempt.firstBlock()) {
            loginHistoryService.record(userId, attempt.blockedBy(), ip);
        }
        long minutes = Math.ceilDiv(attempt.retryAfterSeconds(), 60L);
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(attempt.retryAfterSeconds()))
                .body(Map.of("message", "시도가 많습니다. " + minutes + "분 뒤에 다시 시도해 주세요."));
    }

    private void recordFailure(LoginAttemptLimiter.Attempt attempt, Long userId, LoginHistory.Result result,
            String ip) {
        loginAttemptLimiter.fail(attempt);
        loginHistoryService.record(userId, result, ip);
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        // 쿠키만 지우면 브라우저에서만 사라지고 리프레시 토큰은 서버에 남는다.
        // 남아 있으면 그 값을 가진 쪽은 계속 재발급을 받을 수 있으므로 DB에서도 지운다.
        // 지우는 것은 이 기기의 것 하나뿐이라 다른 기기의 로그인은 유지된다.
        AuthTokenIssuer.readRefreshToken(request).ifPresent(refreshTokenService::revoke);
        authTokenIssuer.clear(response);

        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/me")
    public ResponseEntity<Map<String, String>> deleteCurrentUser(@AuthenticationPrincipal MyUserDetails user, HttpServletResponse response) {
        userService.requestWithdrawal(user.getUserId());
        authTokenIssuer.clear(response);

        return ResponseEntity.ok(Map.of("message", "회원 탈퇴를 요청했습니다."));
    }

    @PatchMapping("/suspend/{userId}")
    public ResponseEntity<Map<String, String>> suspendUser(@PathVariable Long userId, @RequestParam String duration) {
        // 관리자 권한 검사는 SecurityConfig의 hasAuthority("ADMIN")가 담당한다.
        userService.suspendUser(userId, duration);

        return ResponseEntity.ok(Map.of("message", "사용자가 이용 정지가 되었습니다."));
    }

    @PatchMapping("/unsuspend/{userId}")
    public ResponseEntity<Map<String, String>> unsuspendUser(@PathVariable Long userId) {
        // 관리자 권한 검사는 SecurityConfig의 hasAuthority("ADMIN")가 담당한다.
        userService.unsuspendUser(userId);

        return ResponseEntity.ok(Map.of("message", "이용 정지가 해제되었습니다."));
    }

    @PutMapping("/username")
    public ResponseEntity<Map<String, String>> updateUsername(@Valid @RequestBody UserUpdateRequestDto requestDto, @AuthenticationPrincipal MyUserDetails user) {
        String newUsername = requestDto.getUsername();

        if (newUsername == null || newUsername.trim().isEmpty()) {
            throw new IllegalArgumentException("새 닉네임을 입력해주세요.");
        }

        userService.updateUsername(user.getUserId(), newUsername);

        return ResponseEntity.ok(Map.of("message", "닉네임이 수정되었습니다."));
    }

    @PostMapping("/profile-image")
    public ResponseEntity<Map<String, String>> updateProfileImage(
            @RequestParam("profileImage") MultipartFile file,
            @AuthenticationPrincipal MyUserDetails user) {
        String imageUrl = userService.updateProfileImage(user.getUserId(), file);

        return ResponseEntity.ok(Map.of(
                "message", "프로필 이미지가 변경되었습니다.",
                "imageUrl", imageUrl
        ));
    }
}
