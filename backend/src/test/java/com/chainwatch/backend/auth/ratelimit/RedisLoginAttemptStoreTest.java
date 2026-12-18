package com.chainwatch.backend.auth.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class RedisLoginAttemptStoreTest {

    private static final Duration WINDOW = Duration.ofMinutes(15);
    private final LoginRateLimitProperties properties =
            new LoginRateLimitProperties(5, 30, WINDOW, "chainwatch:test:" + UUID.randomUUID() + ":", 20);

    @Test
    void keepsCountingInMemoryWhenRedisIsDown() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new RedisConnectionFailureException("down"));
        when(redis.delete(any(String.class))).thenThrow(new RedisConnectionFailureException("down"));
        RedisLoginAttemptStore store = new RedisLoginAttemptStore(redis, properties);

        assertThat(store.increment("key", WINDOW).count()).isEqualTo(1);
        assertThat(store.increment("key", WINDOW).count()).isEqualTo(2);
        assertThatCode(() -> store.reset("key")).doesNotThrowAnyException();
        assertThat(store.increment("key", WINDOW).count()).isEqualTo(1);
    }

    /** 스크립트 동작은 실제 Redis에서만 확인할 수 있다. localhost:6379가 없으면 건너뛴다. */
    @Test
    void scriptsCountExpireAndResetOnRealRedis() throws Exception {
        LettuceConnectionFactory factory = new LettuceConnectionFactory("localhost", 6379);
        factory.afterPropertiesSet();
        factory.start();
        try {
            StringRedisTemplate redis = new StringRedisTemplate(factory);
            assumeTrue(isUp(redis));
            RedisLoginAttemptStore store = new RedisLoginAttemptStore(redis, properties);

            assertThat(store.increment("key", Duration.ofMillis(800)).count()).isEqualTo(1);
            LoginAttemptStore.Attempts second = store.increment("key", Duration.ofMillis(800));
            assertThat(second.count()).isEqualTo(2);
            assertThat(second.remaining()).isPositive().isLessThanOrEqualTo(Duration.ofMillis(800));
            store.decrement("key");
            assertThat(store.increment("key", WINDOW).count()).isEqualTo(2);
            Thread.sleep(900);
            assertThat(store.increment("key", WINDOW).count()).isEqualTo(1);

            store.decrement("key");
            store.decrement("key");
            assertThat(redis.hasKey(properties.keyPrefix() + "key")).isFalse();
            store.increment("key", WINDOW);
            store.reset("key");
            assertThat(redis.hasKey(properties.keyPrefix() + "key")).isFalse();
        } finally {
            factory.destroy();
        }
    }

    private static boolean isUp(StringRedisTemplate redis) {
        try {
            redis.hasKey("ping");
            return true;
        } catch (RuntimeException exception) {
            return false;
        }
    }
}
