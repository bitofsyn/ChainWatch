package com.chainwatch.backend.auth.ratelimit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** JVM 메모리 기반 저장소. Redis 없이 단독 실행하는 구성과 Redis 장애 중에 쓴다. */
@Component
@ConditionalOnProperty(prefix = "chainwatch.infra", name = "redis-enabled", havingValue = "false")
public class InMemoryLoginAttemptStore implements LoginAttemptStore {

    /** 키는 요청자가 정하는 값에서 나오므로 메모리 사용량에 상한을 둔다. */
    static final int MAX_ENTRIES = 10_000;

    private final Map<String, Entry> entries = new HashMap<>();
    private final Clock clock;

    @Autowired
    public InMemoryLoginAttemptStore() {
        this(Clock.systemUTC());
    }

    InMemoryLoginAttemptStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public synchronized Attempts increment(String key, Duration window) {
        Instant now = clock.instant();
        Entry current = entries.get(key);
        if (current == null || !current.expiresAt().isAfter(now)) {
            if (current == null) {
                makeRoom(now);
            }
            current = new Entry(0, now.plus(window));
        }
        Entry updated = new Entry(current.count() + 1, current.expiresAt());
        entries.put(key, updated);
        return new Attempts(updated.count(), Duration.between(now, updated.expiresAt()));
    }

    @Override
    public synchronized void decrement(String key) {
        entries.computeIfPresent(key, (ignored, entry) ->
                entry.count() <= 1 ? null : new Entry(entry.count() - 1, entry.expiresAt()));
    }

    @Override
    public synchronized void reset(String key) {
        entries.remove(key);
    }

    synchronized int size() {
        return entries.size();
    }

    private void makeRoom(Instant now) {
        if (entries.size() < MAX_ENTRIES) {
            return;
        }
        entries.values().removeIf(entry -> !entry.expiresAt().isAfter(now));
        if (entries.size() >= MAX_ENTRIES) {
            // 한도에 걸린 기록이 밀려나지 않도록 횟수가 가장 적은 것부터, 같으면 먼저 끝나는 것부터 버린다.
            entries.entrySet().stream()
                    .min(Comparator.comparingLong((Map.Entry<String, Entry> entry) -> entry.getValue().count())
                            .thenComparing(entry -> entry.getValue().expiresAt()))
                    .map(Map.Entry::getKey)
                    .ifPresent(entries::remove);
        }
    }

    private record Entry(long count, Instant expiresAt) {
    }
}
