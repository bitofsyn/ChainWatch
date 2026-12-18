package com.chainwatch.backend.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class InMemoryNotificationDeduplicatorTest {

    private static class MutableClock extends Clock {
        private final AtomicReference<Instant> now;

        MutableClock(Instant initial) {
            this.now = new AtomicReference<>(initial);
        }

        void advance(Duration duration) {
            now.updateAndGet(instant -> instant.plus(duration));
        }

        @Override
        public Instant instant() {
            return now.get();
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }

    @Test
    void detectsDuplicateWithinTtl() {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-05T00:00:00Z"));
        var deduplicator = new InMemoryNotificationDeduplicator(Duration.ofMinutes(30), clock);

        deduplicator.markSent("event:1");

        assertThat(deduplicator.isDuplicate("event:1")).isTrue();
        assertThat(deduplicator.isDuplicate("event:2")).isFalse();
    }

    @Test
    void expiresAfterTtl() {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-05T00:00:00Z"));
        var deduplicator = new InMemoryNotificationDeduplicator(Duration.ofMinutes(30), clock);

        deduplicator.markSent("event:1");
        clock.advance(Duration.ofMinutes(31));

        assertThat(deduplicator.isDuplicate("event:1")).isFalse();
    }

    @Test
    void onlyOneOfManyConcurrentClaimsWins() throws Exception {
        var deduplicator = new InMemoryNotificationDeduplicator(Duration.ofMinutes(30), java.time.Clock.systemUTC());
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            var start = new java.util.concurrent.CountDownLatch(1);
            var claims = new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i = 0; i < 8; i++) {
                claims.add(pool.submit(() -> {
                    start.await();
                    return deduplicator.tryClaim("event:race");
                }));
            }
            start.countDown();
            int won = 0;
            for (var claim : claims) {
                if (claim.get()) {
                    won++;
                }
            }
            assertThat(won).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void releasedClaimCanBeTakenAgain() {
        var deduplicator = new InMemoryNotificationDeduplicator(Duration.ofMinutes(30), java.time.Clock.systemUTC());
        assertThat(deduplicator.tryClaim("event:retry")).isTrue();
        assertThat(deduplicator.tryClaim("event:retry")).isFalse();

        deduplicator.release("event:retry");

        assertThat(deduplicator.tryClaim("event:retry")).isTrue();
    }
}
