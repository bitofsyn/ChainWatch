package com.chainwatch.backend.auth.ratelimit;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 로그인 시도 제한.
 *
 * @param maxFailuresPerAccountIp 같은 IP에서 같은 계정으로 window 안에 허용하는 실패 횟수
 * @param maxFailuresPerIp        같은 IP에서 계정과 무관하게 window 안에 허용하는 실패 횟수
 * @param window                  첫 실패부터 횟수를 세는 기간. 지나면 자동으로 풀린다
 * @param maxDemoSessionsPerIp    같은 IP에서 window 안에 발급하는 둘러보기 세션 수
 */
@ConfigurationProperties(prefix = "chainwatch.security.login-rate-limit")
public record LoginRateLimitProperties(
        @DefaultValue("5") int maxFailuresPerAccountIp,
        @DefaultValue("30") int maxFailuresPerIp,
        @DefaultValue("15m") Duration window,
        @DefaultValue("chainwatch:auth:login-attempts:") String keyPrefix,
        @DefaultValue("20") int maxDemoSessionsPerIp
) {
    public LoginRateLimitProperties {
        if (maxFailuresPerAccountIp < 1 || maxFailuresPerIp < 1 || window.toMillis() < 1
                || maxDemoSessionsPerIp < 1) {
            throw new IllegalArgumentException("chainwatch.security.login-rate-limit values must be positive");
        }
    }
}
