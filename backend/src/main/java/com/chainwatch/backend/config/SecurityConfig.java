package com.chainwatch.backend.config;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.core.Authentication;
import com.chainwatch.backend.security.JwtAuthenticationFilter;
import com.chainwatch.backend.security.RestAccessDeniedHandler;
import com.chainwatch.backend.security.RestAuthenticationEntryPoint;
import com.chainwatch.backend.security.SecurityProperties;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    /** application.yml에 들어 있는 로컬 개발용 기본값. 공개 저장소에 노출된 값이므로 운영 사용을 차단한다. */
    private static final String DEFAULT_DEV_JWT_SECRET =
            "chainwatch-local-dev-secret-key-change-in-production-0123456789";
    private static final String DEFAULT_DEV_PASSWORD = "{noop}chainwatch";

    static final String ROLE_ADMIN = "ADMIN";
    static final String ROLE_ANALYST = "ANALYST";
    static final String ROLE_VIEWER = "VIEWER";

    /** 무인증 공개 경로. /api/auth 하위라도 /me·/logout·/password는 인증 체인을 태운다. */
    private static final String[] PUBLIC_PATHS = {
            "/api/auth/login",
            "/api/auth/demo",
            "/api/auth/refresh",
            "/api/auth/password-reset-requests",
            "/api/health",
            "/error",
            "/actuator/health"
    };
    private static final String PROMETHEUS_PATH = "/actuator/prometheus";
    /**
     * 서버 지표와 API 문서. JWT를 켠 환경에서는 ADMIN 전용이다. 둘러보기로 누구나 로그인할 수 있으므로
     * "로그인만 하면 허용"으로는 막히지 않는다. JWT를 끈 로컬 개발에서는 그대로 연다.
     */
    private static final String[] OPERATIONS_PATHS = {
            "/actuator/**",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/v3/api-docs/**",
            "/v3/api-docs.yaml"
    };

    /** 로그인한 모든 역할(조회자 포함)이 볼 수 있는 읽기 전용 데이터. 상태 변경 API는 포함하지 않는다. */
    private static final String[] READ_ONLY_PATHS = {
            "/api/ops/overview",
            "/api/ops/pipeline",
            "/api/events/**",
            "/api/transactions/**",
            "/api/wallets/**",
            "/api/detection/rules",
            "/api/feed/**"
    };

    /** 상태를 변경하는 운영자 제어 API. ADMIN 전용. */
    private static final String[] ADMIN_CONTROL_PATHS = {
            "/api/collector/blocks/**",
            "/api/sanctions/sync"
    };

    /** 탐지 정책 런타임 변경(PATCH). ADMIN 전용. */
    private static final String[] ADMIN_PATCH_PATHS = {
            "/api/detection/rules/thresholds"
    };

    /** ADMIN 전용 경로: 감사 로그 열람, 사용자 계정 관리 전체. */
    private static final String[] ADMIN_READ_PATHS = {
            "/api/audit-logs/**",
            "/api/users/**",
            "/api/admin/**"
    };

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            SecurityProperties properties,
            Environment environment,
            JwtAuthenticationFilter jwtAuthenticationFilter,
            RestAuthenticationEntryPoint restAuthenticationEntryPoint,
            RestAccessDeniedHandler restAccessDeniedHandler,
            @Value("${chainwatch.security.metrics-scrape-token:}") String metricsScrapeToken
    ) throws Exception {
        http.csrf(csrf -> csrf.disable());

        if (properties.jwtEnabled()) {
            if (DEFAULT_DEV_JWT_SECRET.equals(properties.jwtSecret())) {
                throw new IllegalStateException(
                        "chainwatch.security.jwt-secret is still the built-in development default. "
                                + "Set CHAINWATCH_JWT_SECRET to a strong random value "
                                + "(e.g. `openssl rand -hex 32`) before enabling JWT security.");
            }
            if (DEFAULT_DEV_PASSWORD.equals(properties.adminPassword())) {
                log.warn("chainwatch.security.admin-password is still the built-in development default. "
                        + "Set CHAINWATCH_ADMIN_PASSWORD to an encoded strong password for production use.");
            }
            if (DEFAULT_DEV_PASSWORD.equals(properties.analystPassword())) {
                log.warn("chainwatch.security.analyst-password is still the built-in development default. "
                        + "Set CHAINWATCH_ANALYST_PASSWORD to an encoded strong password for production use.");
            }
            http
                    .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                    .authorizeHttpRequests(auth -> auth
                            .requestMatchers(PUBLIC_PATHS).permitAll()
                            .requestMatchers(HttpMethod.GET, PROMETHEUS_PATH).access((authentication, context) ->
                                    new AuthorizationDecision(
                                            hasScrapeToken(context.getRequest(), metricsScrapeToken)
                                                    || isAdmin(authentication.get())))
                            .requestMatchers(OPERATIONS_PATHS).hasRole(ROLE_ADMIN)
                            // 세션 조회·로그아웃·비밀번호 변경은 역할과 무관하게 로그인만 필요하다.
                            .requestMatchers("/api/auth/**").authenticated()
                            .requestMatchers(HttpMethod.GET, READ_ONLY_PATHS)
                                    .hasAnyRole(ROLE_ADMIN, ROLE_ANALYST, ROLE_VIEWER)
                            .requestMatchers(HttpMethod.POST, ADMIN_CONTROL_PATHS).hasRole(ROLE_ADMIN)
                            .requestMatchers(HttpMethod.DELETE, ADMIN_CONTROL_PATHS).hasRole(ROLE_ADMIN)
                            .requestMatchers(HttpMethod.PATCH, ADMIN_PATCH_PATHS).hasRole(ROLE_ADMIN)
                            .requestMatchers(ADMIN_READ_PATHS).hasRole(ROLE_ADMIN)
                            .requestMatchers("/api/**").hasAnyRole(ROLE_ADMIN, ROLE_ANALYST)
                            .anyRequest().authenticated()
                    )
                    .exceptionHandling(handling -> handling
                            .authenticationEntryPoint(restAuthenticationEntryPoint)
                            .accessDeniedHandler(restAccessDeniedHandler))
                    .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);
        } else {
            rejectJwtDisabledOnProductionLikeProfile(environment.getActiveProfiles());
            log.warn("JWT security is DISABLED (chainwatch.security.jwt-enabled=false): "
                    + "all /api endpoints are publicly accessible. Do not use this mode in production.");
            http
                    .authorizeHttpRequests(auth -> auth
                            .requestMatchers(PUBLIC_PATHS).permitAll()
                            .requestMatchers(OPERATIONS_PATHS).permitAll()
                            .requestMatchers("/api/**").permitAll()
                            .anyRequest().authenticated()
                    )
                    // 접근 제어는 하지 않지만, 토큰이 오면 인증 컨텍스트는 채운다.
                    // (/api/auth/me 동작, 감사 로그 actor 실명 기록, 프론트 역할 표시용)
                    .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                    .httpBasic(Customizer.withDefaults());
        }

        return http.build();
    }

    /** Prometheus가 보낸 수집 토큰이 맞는지. 토큰을 설정하지 않았으면 항상 거절한다. */
    private static boolean hasScrapeToken(HttpServletRequest request, String expected) {
        String header = request.getHeader("Authorization");
        if (expected.isBlank() || header == null || !header.startsWith("Bearer ")) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                header.substring("Bearer ".length()).getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isAdmin(Authentication authentication) {
        return authentication != null && authentication.isAuthenticated()
                && authentication.getAuthorities().stream()
                        .anyMatch(authority -> ("ROLE_" + ROLE_ADMIN).equals(authority.getAuthority()));
    }

    /**
     * 운영성 프로필(prod, production, prod-*, staging)에서 JWT 비활성 기동을 fail-fast로 차단한다.
     * jwt-enabled=false는 로컬 개발 편의를 위한 모드이며 운영 환경에서는 전체 API가 무인증 노출된다.
     */
    static void rejectJwtDisabledOnProductionLikeProfile(String[] activeProfiles) {
        for (String profile : activeProfiles) {
            String normalized = profile.toLowerCase(Locale.ROOT);
            if (normalized.contains("prod") || normalized.equals("staging")) {
                throw new IllegalStateException(
                        "chainwatch.security.jwt-enabled=false is not allowed with production-like profile '"
                                + profile + "': every /api endpoint would be publicly accessible. "
                                + "Set CHAINWATCH_JWT_ENABLED=true and configure CHAINWATCH_JWT_SECRET, "
                                + "CHAINWATCH_ADMIN_PASSWORD, CHAINWATCH_ANALYST_PASSWORD before starting.");
            }
        }
    }
}
