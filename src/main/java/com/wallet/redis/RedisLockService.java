package com.wallet.redis;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Minimal distributed lock: SET key token NX PX ttl.
 *
 *  - NX      → only the first caller acquires
 *  - PX ttl  → lock auto-expires if the holder crashes (no permanent deadlock)
 *  - token   → unlock is a Lua compare-and-delete, so a holder whose lock
 *              already expired cannot delete someone else's lock
 *
 * Used where DB row locks don't apply (e.g. payment order processing spanning
 * multiple app instances). For strict correctness across Redis failover you'd
 * evaluate Redlock/ZooKeeper — discussed in the interview guide.
 */
@Service
@RequiredArgsConstructor
public class RedisLockService {

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;

    /** @return lock token if acquired, null otherwise. */
    public String tryLock(String key, Duration ttl) {
        String token = UUID.randomUUID().toString();
        Boolean acquired = redis.opsForValue().setIfAbsent("lock:" + key, token, ttl);
        return Boolean.TRUE.equals(acquired) ? token : null;
    }

    public void unlock(String key, String token) {
        redis.execute(UNLOCK_SCRIPT, List.of("lock:" + key), token);
    }
}
