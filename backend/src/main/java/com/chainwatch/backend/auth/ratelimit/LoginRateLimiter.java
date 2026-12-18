package com.chainwatch.backend.auth.ratelimit;

import com.chainwatch.backend.audit.service.AuditLogService;
import com.chainwatch.backend.auth.exception.InvalidCredentialsException;
import com.chainwatch.backend.auth.exception.LoginRateLimitedException;
import com.chainwatch.backend.auth.ratelimit.LoginAttemptStore.Attempts;
import com.chainwatch.backend.common.metrics.ChainWatchMetrics;
import com.chainwatch.backend.common.web.ClientAddress;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * 로그인 실패 횟수 제한. "계정+IP"와 "IP" 두 기준으로 센다. 계정만으로는 잠그지 않으므로
 * 다른 곳에서 실패를 반복해도 계정 주인은 자기 IP에서 로그인할 수 있다.
 *
 * <p>비밀번호를 확인하기 전에 시도를 먼저 세고 실패가 아니면 되돌린다. 동시에 여러 요청을 보내도 한도를 넘지 못한다.
 * 계정이 있는지 조회하기 전에 판단하므로 없는 계정도 똑같이 제한된다.
 */
@Component
public class LoginRateLimiter {

    static final String AUDIT_ACTION = "LOGIN_RATE_LIMITED";
    /** 여러 방문자가 함께 쓰는 주소는 한 사람의 실패로 모두 막히지 않도록 한도를 이만큼 늘린다. */
    static final int SHARED_ADDRESS_MULTIPLIER = 10;
    private static final String DEMO_ACTOR = "demo";

    private final LoginAttemptStore store;
    private final LoginRateLimitProperties properties;
    private final AuditLogService auditLogService;
    private final ChainWatchMetrics metrics;

    public LoginRateLimiter(LoginAttemptStore store, LoginRateLimitProperties properties,
            AuditLogService auditLogService, ChainWatchMetrics metrics) {
        this.store = store;
        this.properties = properties;
        this.auditLogService = auditLogService;
        this.metrics = metrics;
    }

    public <T> T guard(String username, ClientAddress client, Supplier<T> login) {
        String ip = network(client.value());
        String ipKey = "ip:" + ip;
        String accountIpKey = "account-ip:" + sha256(username.trim().toLowerCase(Locale.ROOT)) + ":" + ip;
        int multiplier = client.shared() ? SHARED_ADDRESS_MULTIPLIER : 1;

        acquire(accountIpKey, (long) properties.maxFailuresPerAccountIp() * multiplier, "account_ip", username);
        try {
            acquire(ipKey, (long) properties.maxFailuresPerIp() * multiplier, "ip", username);
        } catch (LoginRateLimitedException exception) {
            store.decrement(accountIpKey);
            throw exception;
        }

        T result;
        try {
            result = login.get();
        } catch (InvalidCredentialsException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            // DB 장애처럼 비밀번호와 무관한 오류는 실패로 세지 않는다.
            store.decrement(accountIpKey);
            store.decrement(ipKey);
            throw exception;
        }
        store.reset(accountIpKey);
        store.decrement(ipKey);
        return result;
    }

    /**
     * 둘러보기 세션 발급 횟수 제한. 비밀번호 없이 누구나 부를 수 있고 부를 때마다 세션 행이 생기므로,
     * 실패가 아니라 발급 자체를 IP별로 센다.
     */
    public <T> T guardDemo(ClientAddress client, Supplier<T> login) {
        String key = "demo-ip:" + network(client.value());
        int multiplier = client.shared() ? SHARED_ADDRESS_MULTIPLIER : 1;
        acquire(key, (long) properties.maxDemoSessionsPerIp() * multiplier, "demo_ip", DEMO_ACTOR);
        try {
            return login.get();
        } catch (RuntimeException exception) {
            // 세션이 발급되지 않았으면 세지 않는다.
            store.decrement(key);
            throw exception;
        }
    }

    private void acquire(String key, long limit, String scope, String username) {
        Attempts attempts = store.increment(key, properties.window());
        if (attempts.count() <= limit) {
            return;
        }
        long retryAfterSeconds = Math.max(1, (attempts.remaining().toMillis() + 999) / 1000);
        metrics.recordLoginRateLimited(scope);
        if (attempts.count() == limit + 1) {
            // 막힌 요청마다 기록하면 감사 로그가 넘치므로 한도를 처음 넘은 순간만 남긴다. 전체 횟수는 지표로 본다.
            auditLogService.record(username, null, AUDIT_ACTION, "AUTH", username,
                    "Login attempts limited | scope=" + scope + " retryAfterSeconds=" + retryAfterSeconds);
        }
        throw new LoginRateLimitedException(retryAfterSeconds);
    }

    /** IPv6는 한 사람이 /64 대역을 통째로 쓰므로 앞 64비트로 묶는다. */
    private static String network(String ip) {
        if (ip == null) {
            return "unknown";
        }
        if (ip.indexOf(':') < 0) {
            return ip;
        }
        try {
            byte[] prefix = Arrays.copyOf(InetAddress.getByName(ip).getAddress(), 8);
            return HexFormat.of().formatHex(prefix) + "/64";
        } catch (UnknownHostException exception) {
            return ip;
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
