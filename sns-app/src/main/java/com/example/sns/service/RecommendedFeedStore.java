package com.example.sns.service;

import com.example.sns.exception.RecommendStoreUnavailableException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 홈과 검색 탭의 글 id 목록, 인기글 캐시를 두는 Redis.
 *
 * 글 id를 쉼표로 이은 문자열 하나로 저장한다. LIST에 넣고 EXPIRE를 따로 부르면 그 사이에 끊겼을 때
 * 만료 없는 키가 남는데, 문자열은 저장과 만료가 한 명령이다.
 * 목록에 id를 두는 것은 사용자당 하나면 나중에 연 브라우저 탭이 먼저 연 탭의 순서를 바꾸기 때문이다.
 */
@Component
@RequiredArgsConstructor
public class RecommendedFeedStore {
    private static final Duration LIST_TTL = Duration.ofMinutes(30);
    private static final Duration POPULAR_TTL = Duration.ofMinutes(5);
    private static final String POPULAR_KEY = "recommend:popular";

    private final StringRedisTemplate redis;

    /**
     * 저장한 목록의 id를 돌려준다.
     * 비로그인(userId null)은 방문마다 새 id를 주면 키가 계속 쌓이므로 id를 내용에서 만든다. 같은 내용이면 같은 키다.
     */
    public String save(Long userId, List<Long> postIds) {
        String value = join(postIds);
        String listId = userId == null
                ? UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString()
                : UUID.randomUUID().toString();
        call(() -> {
            redis.opsForValue().set(listKey(userId, listId), value, LIST_TTL);
            return null;
        });
        return listId;
    }

    /** 없거나 만료됐으면 비어 있다. 읽을 때마다 만료를 늦춰 보고 있는 목록이 사라지지 않게 한다 */
    public Optional<List<Long>> find(Long userId, String listId) {
        return call(() -> Optional.ofNullable(redis.opsForValue().getAndExpire(listKey(userId, listId), LIST_TTL)))
                .map(this::split);
    }

    public void savePopular(List<Long> postIds) {
        call(() -> {
            redis.opsForValue().set(POPULAR_KEY, join(postIds), POPULAR_TTL);
            return null;
        });
    }

    public Optional<List<Long>> findPopular() {
        return call(() -> Optional.ofNullable(redis.opsForValue().get(POPULAR_KEY)))
                .map(this::split);
    }

    // userId가 키에 들어가므로 남의 목록 id로는 읽을 수 없다
    private String listKey(Long userId, String listId) {
        return "recommend:feed:" + (userId == null ? "guest" : userId) + ":" + listId;
    }

    private String join(List<Long> postIds) {
        return postIds.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    private List<Long> split(String value) {
        return value.isEmpty() ? List.of() : Arrays.stream(value.split(",")).map(Long::valueOf).toList();
    }

    // Redis 예외와 DB 예외는 둘 다 DataAccessException이라, 여기서 바꿔 두어야 부르는 쪽이 Redis 장애만 가려낸다
    private <T> T call(Supplier<T> command) {
        try {
            return command.get();
        } catch (DataAccessException e) {
            throw new RecommendStoreUnavailableException(e);
        }
    }
}
