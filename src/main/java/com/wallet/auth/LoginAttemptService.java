package com.wallet.auth;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Brute-force protection backed by Redis (works across app instances,
 * unlike an in-memory map). Key auto-expires — no cleanup job needed.
 */
@Service
@RequiredArgsConstructor
public class LoginAttemptService {

    private static final int MAX_ATTEMPTS = 5;
    private static final Duration WINDOW = Duration.ofMinutes(15);

    private final StringRedisTemplate redis;

    private String key(String email) {
        return "login:attempts:" + email.toLowerCase();
    }

    public boolean isBlocked(String email) {
        String value = redis.opsForValue().get(key(email));
        return value != null && Integer.parseInt(value) >= MAX_ATTEMPTS;
    }

    public void recordFailure(String email) {
        String k = key(email);
        Long attempts = redis.opsForValue().increment(k);
        if (attempts != null && attempts == 1) {
            redis.expire(k, WINDOW);   // start the window on first failure
        }
    }

    public void reset(String email) {
        redis.delete(key(email));
    }
}
