package com.example.sns.service;

import com.example.sns.dto.SuspendedUserDto;
import com.example.sns.dto.UserProfileDto;
import com.example.sns.dto.UserSignUpRequest;
import com.example.sns.entity.User.Role;
import com.example.sns.entity.User;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.DeletedTarget;
import com.example.sns.exception.NotFoundException;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.util.DateTimeDisplay;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
public class UserService {
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final FileStorageService fileStorageService;
    private final PostRepository postRepository;
    private final CommentRepository commentRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final ChatService chatService;

    public void signup(UserSignUpRequest request) {
        if (userRepository.existsByUsername(request.getUsername())) {
            throw new IllegalArgumentException("이미 존재하는 ID입니다.");
        }

        User user = User.builder()
                .username(request.getUsername())
                .password(passwordEncoder.encode(request.getPassword()))
                .role(User.Role.USER)
                .build();

        userRepository.save(user);
    }

    @Transactional
    public void deleteUser(String username) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));

        // 함께 지워지는 것 중 알림이 가리킬 수 있는 대상은 지우기 전에 조회해 둔다.
        // 내 댓글에 달린 남의 답글은 cascade로 지워지는데, 그 답글의 알림은 보낸 사람과 받는 사람이 모두 남일 수 있다
        Long userId = user.getId();
        List<Long> postIds = postRepository.findIdsByAuthorId(userId);
        List<Long> replyIds = commentRepository.findOthersReplyIdsByParentAuthorId(userId);

        // 회원보다 먼저 지운다. 기존 DB의 chat_room, chat_message에는 예전에 만든 외래 키가 남아 있어 순서가 바뀌면 탈퇴가 실패한다
        chatService.deleteAllOf(userId);
        userRepository.delete(user);

        publishDeleted(DeletedTarget.Kind.USER, userId);
        postIds.forEach(postId -> publishDeleted(DeletedTarget.Kind.POST, postId));
        replyIds.forEach(replyId -> publishDeleted(DeletedTarget.Kind.COMMENT, replyId));
    }

    private void publishDeleted(DeletedTarget.Kind kind, Long id) {
        eventPublisher.publishEvent(NotificationEvent.targetDeleted(kind, id));
    }

    @Transactional
    public void suspendUser(Long userId, String duration) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));

        if (user.getRole() == User.Role.ADMIN) {
            throw new IllegalArgumentException("관리자는 정지할 수 없습니다.");
        }

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime until;

        switch (duration) {
            case "1d" -> until = now.plusDays(1);
            case "3d" -> until = now.plusDays(3);
            case "7d" -> until = now.plusDays(7);
            case "30d" -> until = now.plusDays(30);
            case "90d" -> until = now.plusDays(90);
            case "forever" -> until = LocalDateTime.of(9999, 12, 31, 0, 0);
            default -> throw new IllegalArgumentException("잘못된 정지 기간입니다.");
        }

        user.setSuspendedUntil(until);

        userRepository.save(user);
    }

    public UserProfileDto getProfileById(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));

        return new UserProfileDto(
                user.getUsername(),
                user.getProfileImageUrl(),
                user.isSuspended()
        );
    }

    public List<SuspendedUserDto> getSuspendedUsers() {
        return userRepository.findBySuspendedUntilAfterOrderBySuspendedUntilAsc(LocalDateTime.now()).stream()
                .map(user -> new SuspendedUserDto(
                        user.getId(),
                        user.getUsername(),
                        user.getSuspendedUntil().getYear() >= 9999
                                ? "영구 정지"
                                : DateTimeDisplay.minutes(user.getSuspendedUntil())
                ))
                .collect(Collectors.toList());
    }

    @Transactional
    public void unsuspendUser(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));

        user.setSuspendedUntil(null);
    }

    /** 사진을 먼저 올리고 그 뒤에 트랜잭션을 여는 이유, id를 받는 이유는 PostService.createPost와 같다 */
    public String updateProfileImage(Long userId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("이미지 파일을 선택해주세요.");
        }

        String url = fileStorageService.storeImage(file, "profile_" + userId);
        transactionTemplate.executeWithoutResult(status -> userRepository.findById(userId)
                .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."))
                .setProfileImageUrl(url));
        return url;
    }

    @Transactional
    public void updateUsername(Long userId, String newUsername) {
        if (userRepository.existsByUsername(newUsername)) {
            throw new IllegalArgumentException("이미 사용 중인 닉네임입니다.");
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));

        user.updateUsername(newUsername);
    }
}
