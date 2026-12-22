package com.example.sns.support;

import com.example.messages.member.MemberEvent;
import com.example.sns.entity.User;
import com.example.sns.repository.UserRepository;
import com.example.sns.service.DmMemberService;
import com.example.sns.util.JwtUtil;
import jakarta.servlet.http.Cookie;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 테스트용 사용자와 로그인 쿠키. 운영에서는 회원 이벤트로 생기는 DM 회원 사본도 함께 만든다.
 *
 * 테스트 클래스마다 따로 만들면 사용자 필드나 쿠키 이름이 바뀔 때 전부 고쳐야 하므로 여기 한 곳에 둔다.
 * 테스트는 이걸 주입받아 쓴다. 테스트 소스도 com.example.sns 아래라 @SpringBootTest의 컴포넌트 스캔에 잡힌다.
 * 사용자 이름은 10자 이하여야 한다(User.username 길이 제한).
 */
@Component
public class TestUsers {

    private final UserRepository userRepository;
    private final String encodedPassword;
    private final JwtUtil jwtUtil;
    private final DmMemberService dmMemberService;

    public TestUsers(UserRepository userRepository, PasswordEncoder passwordEncoder, JwtUtil jwtUtil,
                     DmMemberService dmMemberService) {
        this.userRepository = userRepository;
        // BCrypt는 느려서, 사용자를 수십 명 만드는 테스트를 위해 해시를 한 번만 만든다
        this.encodedPassword = passwordEncoder.encode("Test1234!");
        this.jwtUtil = jwtUtil;
        this.dmMemberService = dmMemberService;
    }

    public User create(String username) {
        return create(username, User.Role.USER);
    }

    public User create(String username, User.Role role) {
        User user = new User();
        user.setUsername(username);
        user.setPassword(encodedPassword);
        user.setRole(role);
        userRepository.save(user);
        dmMemberService.apply(MemberEvent.of(user.getId(), user.getVersion(), username, null, null));
        return user;
    }

    public Cookie cookie(User user) {
        return new Cookie("JWT_TOKEN",
                jwtUtil.generateToken(user.getId(), user.getUsername(), user.getRole().name()));
    }
}
