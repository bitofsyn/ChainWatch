package com.chainwatch.backend.auth.ratelimit;

import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Redis 기반 저장소. 인스턴스가 여러 대이거나 재시작해도 횟수가 유지된다.
 * Redis 장애 시에는 제한을 풀지 않고 이 인스턴스의 메모리에서 이어서 센다.
 */
@Component
@ConditionalOnProperty(prefix = "chainwatch.infra", name = "redis-enabled", havingValue = "true", matchIfMissing = true)
public class RedisLoginAttemptStore implements LoginAttemptStore {

    private static final Logger log = LoggerFactory.getLogger(RedisLoginAttemptStore.class);

    /** 만료 시각이 없는 키가 남아 영구히 잠기는 일이 없도록 증가와 만료 설정을 한 번에 처리한다. */
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> INCREMENT = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            local ttl = redis.call('PTTL', KEYS[1])
            if ttl < 0 then
              redis.call('PEXPIRE', KEYS[1], ARGV[1])
              ttl = tonumber(ARGV[1])
            end
            return {count, ttl}
            """, List.class);

    /** 그사이 만료된 키를 음수로 다시 만들지 않는다. */
    private static final RedisScript<Long> DECREMENT = new DefaultRedisScript<>("""
            local count = tonumber(redis.call('GET', KEYS[1]) or '0')
            if count <= 1 then
              return redis.call('DEL', KEYS[1])
            end
            return redis.call('DECR', KEYS[1])
            """, Long.class);

    private final StringRedisTemplate redis;
    private final String keyPrefix;
    private final InMemoryLoginAttemptStore fallback = new InMemoryLoginAttemptStore();

    public RedisLoginAttemptStore(StringRedisTemplate redis, LoginRateLimitProperties properties) {
        this.redis = redis;
        this.keyPrefix = properties.keyPrefix();
    }

    @Override
    public Attempts increment(String key, Duration window) {
        try {
            List<?> result = redis.execute(INCREMENT, List.of(keyPrefix + key), String.valueOf(window.toMillis()));
            return new Attempts(((Number) result.get(0)).longValue(),
                    Duration.ofMillis(((Number) result.get(1)).longValue()));
        } catch (DataAccessException exception) {
            log.warn("login attempt store unavailable, counting in memory | error={}", exception.getMessage());
            return fallback.increment(key, window);
        }
    }

    @Override
    public void decrement(String key) {
        fallback.decrement(key);
        try {
            redis.execute(DECREMENT, List.of(keyPrefix + key));
        } catch (DataAccessException exception) {
            log.warn("login attempt decrement failed | error={}", exception.getMessage());
        }
    }

    @Override
    public void reset(String key) {
        fallback.reset(key);
        try {
            redis.delete(keyPrefix + key);
        } catch (DataAccessException exception) {
            log.warn("login attempt reset failed | error={}", exception.getMessage());
        }
    }
}
