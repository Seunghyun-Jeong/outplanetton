package com.example.sns.service;

import com.example.sns.entity.PhotoDeletion;
import com.example.sns.repository.PhotoDeletionRepository;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 글 삭제, 탈퇴, 프로필 사진 변경으로 쓰지 않게 된 사진을 저장소에서 지운다.
 * DB를 바꾸는 트랜잭션에서는 지울 사진을 적기만 하고, 파일은 PhotoDeletionScheduler가 나중에 지운다.
 * 그래서 롤백되면 사진이 남고, 저장소가 멈춰도 요청은 성공한다.
 *
 * 커밋 뒤 바로 지우지 않는 이유: 그때 저장소가 멈춰 있거나 서버가 죽으면 지울 파일을 아는 곳이 없어 영영 남는다.
 * Kafka Outbox를 쓰지 않는 이유: 적는 앱과 지우는 앱이 같아 브로커를 거칠 일이 없다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PhotoDeletionService {

    private static final int BATCH_SIZE = 100;

    /**
     * 이 시간이 지나면 새 행을 시작하지 않는다. 저장소가 멈추면 호출마다 최대 5초(call-timeout), 한 행이 최대 3번
     * 호출이라 마지막 행까지 약 35초로 ShedLock 잠금 1분 안에 끝난다.
     */
    private static final Duration TIME_LIMIT = Duration.ofSeconds(20);

    private final PhotoDeletionRepository photoDeletionRepository;
    private final FileStorageService fileStorageService;

    /** 사진이 없으면 적지 않는다. MANDATORY인 이유는 OutboxEventListener와 같다 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void schedule(String imageUrl) {
        if (imageUrl == null || imageUrl.isEmpty()) {
            return;
        }
        photoDeletionRepository.save(new PhotoDeletion(imageUrl));
    }

    /** 저장소 호출 동안 DB 커넥션을 점유하지 않도록 트랜잭션으로 묶지 않는다 */
    public void deletePending() {
        long startedAt = System.nanoTime();
        long lastId = 0;
        int failed = 0;
        RuntimeException failure = null;
        List<PhotoDeletion> batch;
        do {
            batch = photoDeletionRepository.findByIdGreaterThanOrderById(lastId, Limit.of(BATCH_SIZE));
            List<PhotoDeletion> deleted = new ArrayList<>();
            for (PhotoDeletion row : batch) {
                if (System.nanoTime() - startedAt >= TIME_LIMIT.toNanos()) {
                    break;
                }
                lastId = row.getId();
                try {
                    fileStorageService.delete(row.getImageUrl());
                    deleted.add(row);
                } catch (RuntimeException e) {
                    // 한 행의 문제가 뒤 행을 막지 않게 남겨 두고 넘어간다
                    failed++;
                    failure = e;
                }
            }
            photoDeletionRepository.deleteAllInBatch(deleted);
        } while (batch.size() == BATCH_SIZE && System.nanoTime() - startedAt < TIME_LIMIT.toNanos());

        if (failure != null) {
            log.warn("사진 {}건을 지우지 못했다. 다음 실행에서 다시 시도한다: {}",
                    failed, NestedExceptionUtils.getMostSpecificCause(failure).toString());
        }
    }
}
