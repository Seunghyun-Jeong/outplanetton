package com.example.sns.service;

import com.example.sns.dto.SuspendedUserDto;
import com.example.sns.dto.UserProfileDto;
import com.example.sns.dto.UserSignUpRequest;
import com.example.sns.entity.User.Role;
import com.example.sns.entity.User;
import com.example.messages.member.MemberEvent;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.DeletedTarget;
import com.example.messages.push.PushPublisher;
import com.example.messages.web.NotFoundException;
import com.example.messages.web.PhotoUrls;
import com.example.sns.exception.DuplicateUsernameException;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import com.example.sns.util.DateTimeDisplay;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
public class UserService {
    private static final int SAVE_USERNAME_ATTEMPTS = 3;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final FileStorageService fileStorageService;
    private final PostRepository postRepository;
    private final CommentRepository commentRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final PhotoUrls photoUrls;
    private final PhotoDeletionService photoDeletionService;
    private final UserBlockService userBlockService;
    private final PushPublisher pushPublisher;

    public void signup(UserSignUpRequest request) {
        if (userRepository.existsByUsername(request.getUsername())) {
            throw new DuplicateUsernameException();
        }

        // 해시는 느려서 트랜잭션 밖에서 만든다. 안에서 만들면 그동안 DB 커넥션을 점유한다
        String encodedPassword = passwordEncoder.encode(request.getPassword());
        saveUsername(request.getUsername(), DuplicateUsernameException::new, () -> {
            // 롤백돼도 객체에는 id가 남아 다시 쓰면 save가 merge가 되므로 시도마다 새로 만든다
            User user = User.builder()
                    .username(request.getUsername())
                    .password(encodedPassword)
                    .role(User.Role.USER)
                    .build();
            userRepository.save(user);
            publishState(user);
        });
    }

    /**
     * 중복 확인 뒤 저장하기 전에 다른 요청이 같은 이름을 먼저 저장하면 유니크 제약에 걸린다. 그때도 중복 오류로 답한다.
     * 제약 이름은 Hibernate가 만든 값이고 H2와 MySQL의 표기가 달라, 롤백한 뒤 이름이 있는지 다시 조회해 구분한다.
     *
     * 방금 비워진 이름을 동시에 저장하면 MySQL에서는 데드락이 날 수 있다. 그 직후에는 이긴 쪽이 아직 커밋 전일 수 있어
     * 조회로는 중복인지 알 수 없으므로 트랜잭션을 처음부터 다시 실행한다
     */
    private void saveUsername(String username, Supplier<IllegalArgumentException> duplicate, Runnable change) {
        for (int attempt = 1; ; attempt++) {
            try {
                transactionTemplate.executeWithoutResult(status -> change.run());
                return;
            } catch (CannotAcquireLockException e) {
                if (attempt == SAVE_USERNAME_ATTEMPTS) {
                    throw e;
                }
            } catch (DataIntegrityViolationException e) {
                if (userRepository.existsByUsername(username)) {
                    throw duplicate.get();
                }
                throw e;
            }
        }
    }

    /**
     * 토큰 버전을 올려 지금까지 발급한 토큰을 모두 무효로 하고 소켓을 닫는다. 이 기기의 새 토큰은 돌려준 회원으로 발급한다.
     * verifiedHash는 현재 비밀번호를 확인할 때 쓴 해시다. 확인과 새 해시 계산은 느려 트랜잭션 밖에서 한다
     */
    public User changePassword(Long userId, String verifiedHash, String newPassword) {
        String encoded = passwordEncoder.encode(newPassword);
        return transactionTemplate.execute(status -> {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));
            // 확인한 뒤 그사이 다른 요청이 바꿨으면, 확인한 비밀번호는 이미 현재 비밀번호가 아니다
            if (!user.getPassword().equals(verifiedHash)) {
                throw new OptimisticLockingFailureException("password changed by another request");
            }
            user.changePassword(encoded);
            publishState(user);
            pushPublisher.closeSockets(userId);
            return user;
        });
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

        postRepository.findImageUrlsByAuthorId(userId).forEach(photoDeletionService::schedule);
        photoDeletionService.schedule(user.getProfileImageUrl());

        userBlockService.deleteAllOf(userId);
        userRepository.delete(user);

        eventPublisher.publishEvent(MemberEvent.withdrawn(userId, user.getVersion()));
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
        publishState(user);
    }

    public UserProfileDto getProfileById(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));

        return new UserProfileDto(
                user.getUsername(),
                photoUrls.of(user.getProfileImageUrl()),
                user.isSuspended(),
                user.getRole() == User.Role.ADMIN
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
        publishState(user);
    }

    /** 사진을 먼저 올리고 그 뒤에 트랜잭션을 여는 이유, id를 받는 이유는 PostService.createPost와 같다 */
    public String updateProfileImage(Long userId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("이미지 파일을 선택해주세요.");
        }

        String url = fileStorageService.storeProfileImage(file, "profile_" + userId);
        transactionTemplate.executeWithoutResult(status -> {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));
            // DB에는 지금 주소만 남아, 여기서 적지 않으면 옛 파일은 탈퇴 때도 찾을 수 없다
            photoDeletionService.schedule(user.getProfileImageUrl());
            user.setProfileImageUrl(url);
            publishState(user);
        });
        return photoUrls.of(url);
    }

    public void updateUsername(Long userId, String newUsername) {
        Supplier<IllegalArgumentException> duplicate =
                () -> new IllegalArgumentException("이미 사용 중인 닉네임입니다.");
        saveUsername(newUsername, duplicate, () -> {
            if (userRepository.existsByUsername(newUsername)) {
                throw duplicate.get();
            }

            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));

            user.updateUsername(newUsername);
            publishState(user);
        });
    }

    /** DM 회원 사본이 따라오도록 지금 상태 전체를 알린다. 회원을 바꾸는 곳은 모두 이것을 부른다 */
    private void publishState(User user) {
        // 버전은 flush할 때 올라간다. 올라간 값을 담아야 받는 쪽이 옛 이벤트로 보지 않는다
        userRepository.flush();
        eventPublisher.publishEvent(MemberEvent.of(user.getId(), user.getVersion(), user.getUsername(),
                user.getProfileImageUrl(), user.getSuspendedUntil(), user.getTokenVersion()));
    }
}
