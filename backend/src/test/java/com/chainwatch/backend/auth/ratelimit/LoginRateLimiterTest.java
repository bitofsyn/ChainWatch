package com.chainwatch.backend.auth.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.chainwatch.backend.audit.service.AuditLogService;
import com.chainwatch.backend.auth.exception.InvalidCredentialsException;
import com.chainwatch.backend.auth.exception.LoginRateLimitedException;
import com.chainwatch.backend.common.metrics.ChainWatchMetrics;
import com.chainwatch.backend.common.web.ClientAddress;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class LoginRateLimiterTest {

    private static final ClientAddress ATTACKER = new ClientAddress("198.51.100.1", false);
    private static final ClientAddress OWNER = new ClientAddress("198.51.100.2", false);

    private final MutableClock clock = new MutableClock();
    private final InMemoryLoginAttemptStore store = new InMemoryLoginAttemptStore(clock);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final LoginRateLimiter limiter = new LoginRateLimiter(store,
            new LoginRateLimitProperties(3, 6, Duration.ofMinutes(15), "test:", 2), audit,
            new ChainWatchMetrics(registry));

    @Test
    void blocksAccountFromOneIpAndReleasesAfterWindow() {
        fail("admin", ATTACKER, 3);
        clock.advance(Duration.ofMinutes(5));
        assertThatThrownBy(() -> limiter.guard("Admin ", ATTACKER, () -> "ok"))
                .isInstanceOfSatisfying(LoginRateLimitedException.class,
                        exception -> assertThat(exception.retryAfterSeconds()).isEqualTo(600));

        // 막힌 동안의 재시도는 제한 시간을 늘리지 않는다.
        clock.advance(Duration.ofMinutes(10));
        assertThat(limiter.guard("admin", ATTACKER, () -> "ok")).isEqualTo("ok");
    }

    @Test
    void limitsDemoSessionsPerIpAndDoesNotCountRefusedOnes() {
        assertThatThrownBy(() -> limiter.guardDemo(ATTACKER, () -> {
            throw new InvalidCredentialsException();
        })).isInstanceOf(InvalidCredentialsException.class);
        assertThat(limiter.guardDemo(ATTACKER, () -> "ok")).isEqualTo("ok");
        assertThat(limiter.guardDemo(ATTACKER, () -> "ok")).isEqualTo("ok");

        assertThatThrownBy(() -> limiter.guardDemo(ATTACKER, () -> "ok"))
                .isInstanceOf(LoginRateLimitedException.class);
        assertThat(limiter.guardDemo(OWNER, () -> "ok")).isEqualTo("ok");

        clock.advance(Duration.ofMinutes(15));
        assertThat(limiter.guardDemo(ATTACKER, () -> "ok")).isEqualTo("ok");
    }

    @Test
    void failuresElsewhereDoNotLockOutAccountOwner() {
        fail("admin", ATTACKER, 3);
        assertBlocked("admin", ATTACKER);
        assertThat(limiter.guard("admin", OWNER, () -> "ok")).isEqualTo("ok");
    }

    @Test
    void blocksIpThatTriesManyAccounts() {
        IntStream.range(0, 6).forEach(i -> fail("user-" + i, ATTACKER, 1));
        assertBlocked("another", ATTACKER);
        assertThat(registry.counter("chainwatch.auth.login.rate.limited", "scope", "ip").count()).isEqualTo(1);
    }

    @Test
    void successClearsAccountFailuresAndIsNotCounted() {
        for (int i = 0; i < 3; i++) {
            limiter.guard("admin", OWNER, () -> "ok");
        }
        fail("admin", OWNER, 2);
        limiter.guard("admin", OWNER, () -> "ok");
        fail("admin", OWNER, 3);
        assertBlocked("admin", OWNER);
    }

    @Test
    void errorsUnrelatedToCredentialsAreNotCounted() {
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> limiter.guard("admin", OWNER, () -> {
                throw new IllegalStateException("db down");
            })).isInstanceOf(IllegalStateException.class);
        }
        assertThat(limiter.guard("admin", OWNER, () -> "ok")).isEqualTo("ok");
    }

    @Test
    void groupsIpv6ByNetwork() {
        IntStream.rangeClosed(1, 3).forEach(i ->
                fail("admin", new ClientAddress("2001:db8:0:1:0:0:0:" + i, false), 1));
        assertBlocked("admin", new ClientAddress("2001:db8:0:1:0:0:0:ffff", false));
        assertThat(limiter.guard("admin", new ClientAddress("2001:db8:0:2:0:0:0:1", false), () -> "ok")).isEqualTo("ok");
    }

    @Test
    void sharedAddressGetsLooserLimit() {
        ClientAddress shared = new ClientAddress("2a06:98c0:3600:0:0:0:0:103", true);
        fail("admin", shared, 30);
        assertBlocked("admin", shared);
    }

    @Test
    void auditsOncePerWindowButCountsEveryRejection() {
        fail("admin", ATTACKER, 3);
        assertBlocked("admin", ATTACKER);
        assertBlocked("admin", ATTACKER);
        verify(audit, times(1)).record(eq("admin"), any(), eq("LOGIN_RATE_LIMITED"), any(), any(), any());
        assertThat(registry.counter("chainwatch.auth.login.rate.limited", "scope", "account_ip").count()).isEqualTo(2);
    }

    @Test
    void concurrentAttemptsCannotExceedLimit() {
        AtomicInteger checked = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        CompletableFuture<?>[] tasks = IntStream.range(0, 20).mapToObj(i -> CompletableFuture.runAsync(() -> {
            try {
                start.await();
                limiter.guard("admin", ATTACKER, () -> {
                    checked.incrementAndGet();
                    throw new InvalidCredentialsException();
                });
            } catch (InvalidCredentialsException | LoginRateLimitedException ignored) {
                // 둘 중 하나로 끝난다.
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        })).toArray(CompletableFuture[]::new);
        start.countDown();
        CompletableFuture.allOf(tasks).join();
        assertThat(checked.get()).isEqualTo(3);
    }

    @Test
    void memoryStoreIsBoundedAndKeepsHighCounts() {
        Duration window = Duration.ofMinutes(15);
        store.increment("busy", window);
        store.increment("busy", window);
        for (int i = 0; i < InMemoryLoginAttemptStore.MAX_ENTRIES + 50; i++) {
            store.increment("key-" + i, window);
        }
        assertThat(store.size()).isEqualTo(InMemoryLoginAttemptStore.MAX_ENTRIES);
        assertThat(store.increment("busy", window).count()).isEqualTo(3);
    }

    private void fail(String username, ClientAddress client, int times) {
        for (int i = 0; i < times; i++) {
            assertThatThrownBy(() -> limiter.guard(username, client, () -> {
                throw new InvalidCredentialsException();
            })).isInstanceOf(InvalidCredentialsException.class);
        }
    }

    private void assertBlocked(String username, ClientAddress client) {
        assertThatThrownBy(() -> limiter.guard(username, client, () -> "ok"))
                .isInstanceOf(LoginRateLimitedException.class);
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-17T00:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
    }
}
