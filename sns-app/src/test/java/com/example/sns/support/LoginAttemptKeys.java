package com.example.sns.support;

import java.util.Set;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 로그인 시도 횟수 키. 테스트 Redis는 모든 테스트 클래스가 나눠 쓰므로, 같은 IP로 실패한 앞 테스트의 횟수가 남는다.
 */
public final class LoginAttemptKeys {

    private LoginAttemptKeys() {
    }

    public static Set<String> all(StringRedisTemplate redis) {
        return redis.keys("login-attempt:*");
    }

    public static void clear(StringRedisTemplate redis) {
        redis.delete(all(redis));
    }
}
