package com.example.sns.service;

import com.example.messages.logging.RequestId;
import com.example.sns.entity.LoginHistory;
import com.example.sns.repository.LoginHistoryRepository;
import java.time.Duration;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class LoginHistoryService {

    private static final Duration RETENTION = Duration.ofDays(90);

    private final LoginHistoryRepository loginHistoryRepository;

    /**
     * 저장이 실패해도 로그인은 되어야 한다. @Transactional을 붙이지 않는 이유: save가 자기 트랜잭션에서 커밋해야
     * 커밋 때 나는 예외까지 여기서 잡힌다.
     * 비동기로 하지 않는 이유: 서버가 꺼질 때 이력을 잃을 수 있고, 줄일 수 있는 시간은 INSERT 한 번뿐이다.
     */
    public void record(Long userId, LoginHistory.Result result, String ip) {
        try {
            loginHistoryRepository.save(
                    new LoginHistory(userId, result, ip, RequestId.current(), LocalDateTime.now()));
        } catch (RuntimeException e) {
            // 앱 로그는 마스킹 없이 수집되고 DB 오류 메시지에는 저장하려던 값이 들어갈 수 있어 예외 종류만 남긴다
            log.warn("로그인 이력 저장 실패: {}", e.getClass().getSimpleName());
        }
    }

    @Scheduled(cron = "0 15 4 * * *")
    @SchedulerLock(name = "loginHistoryCleanup", lockAtMostFor = "PT10M")
    public void cleanUp() {
        loginHistoryRepository.deleteCreatedBefore(LocalDateTime.now().minus(RETENTION));
    }
}
