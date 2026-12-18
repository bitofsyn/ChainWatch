package com.chainwatch.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chainwatch.backend.auth.domain.RefreshToken;
import com.chainwatch.backend.auth.repository.RefreshTokenRepository;
import com.chainwatch.backend.auth.service.RefreshTokenService;
import com.chainwatch.backend.user.domain.UserAccount;
import com.chainwatch.backend.user.domain.UserRole;
import com.chainwatch.backend.user.repository.UserAccountRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 리프레시 토큰의 만료·폐기·비활성 계정 거부와 오래된 행 정리 규칙.
 * 회전·재사용 감지는 RefreshTokenRotationTest가 본다. 컨텍스트를 공유하려고 같은 속성을 쓴다.
 */
@SpringBootTest(properties = {
        "chainwatch.security.jwt-enabled=true",
        "chainwatch.security.jwt-secret=test-secret-key-for-refresh-rotation-tests-0123456789"
})
@AutoConfigureMockMvc
class RefreshTokenExpiryAndCleanupTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private RefreshTokenService refreshTokenService;

    @Autowired
    private UserAccountRepository userAccountRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void expiredRefreshTokenIsRejected() throws Exception {
        UserAccount user = freshUser();
        Instant now = Instant.now();
        String expired = store(user, now.minus(15, ChronoUnit.DAYS), now.minus(1, ChronoUnit.MINUTES), false);

        refresh(expired)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
    }

    @Test
    void expiredTokenIsNotTreatedAsTheftAndLeavesOtherSessionsAlone() throws Exception {
        // 만료는 흔한 일이다. 재사용(탈취)처럼 다뤄 다른 기기 세션까지 끊으면 안 된다.
        UserAccount user = freshUser();
        Instant now = Instant.now();
        String expired = store(user, now.minus(15, ChronoUnit.DAYS), now.minus(1, ChronoUnit.MINUTES), false);
        String live = refreshTokenService.issue(user);

        refresh(expired).andExpect(status().isUnauthorized());

        assertThat(userAccountRepository.findById(user.getId()).orElseThrow().getAccessTokenVersion())
                .isEqualTo(user.getAccessTokenVersion());
        refresh(live).andExpect(status().isOk());
    }

    @Test
    void expiredTokenStaysRejectedOnRepeatedAttempts() throws Exception {
        // 거부된 요청이 토큰 상태를 바꿔 두 번째 시도에서 다른 결과가 나오지 않는지 확인
        UserAccount user = freshUser();
        Instant now = Instant.now();
        String expired = store(user, now.minus(15, ChronoUnit.DAYS), now.minus(1, ChronoUnit.MINUTES), false);

        refresh(expired).andExpect(status().isUnauthorized());
        refresh(expired).andExpect(status().isUnauthorized());

        RefreshToken row = refreshTokenRepository.findByTokenHash(sha256(expired)).orElseThrow();
        assertThat(row.isRevoked()).isFalse();
        assertThat(row.getReplacedByTokenHash()).isNull();
    }

    @Test
    void revokedButNeverRotatedTokenIsRejectedWithoutRevokingOtherSessions() throws Exception {
        // 로그아웃으로 폐기된 토큰(교체 토큰 없음)은 재사용 신호가 아니다
        UserAccount user = freshUser();
        String loggedOut = refreshTokenService.issue(user);
        String otherDevice = refreshTokenService.issue(user);
        refreshTokenService.revoke(loggedOut);

        refresh(loggedOut)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
        refresh(otherDevice).andExpect(status().isOk());
    }

    @Test
    void refreshTokenOfDeactivatedUserIsRejected() throws Exception {
        UserAccount user = freshUser();
        String token = refreshTokenService.issue(user);
        user.deactivate();
        userAccountRepository.save(user);

        refresh(token)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
    }

    @Test
    void blankRefreshTokenIsRejectedAsBadRequest() throws Exception {
        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void cleanupDeletesLongExpiredAndLongRevokedRowsAndKeepsTheRest() {
        UserAccount user = freshUser();
        Instant now = Instant.now();
        // 보존 기간(30일)보다 오래전에 만료된 행
        String expiredLongAgo = store(user, now.minus(60, ChronoUnit.DAYS), now.minus(31, ChronoUnit.DAYS), false);
        // 오래전에 발급되어 폐기된 행(만료 시각은 아직 남았더라도 지운다)
        String revokedLongAgo = store(user, now.minus(31, ChronoUnit.DAYS), now.plus(1, ChronoUnit.DAYS), true);
        // 최근에 만료된 행: 재사용 감지에 쓰이므로 보존 기간 동안 남긴다
        String expiredRecently = store(user, now.minus(20, ChronoUnit.DAYS), now.minus(1, ChronoUnit.DAYS), false);
        // 최근에 폐기된 행
        String revokedRecently = store(user, now.minus(1, ChronoUnit.DAYS), now.plus(13, ChronoUnit.DAYS), true);
        // 오래전에 발급됐지만 아직 유효한 행
        String liveOld = store(user, now.minus(31, ChronoUnit.DAYS), now.plus(1, ChronoUnit.DAYS), false);
        String liveNew = refreshTokenService.issue(user);

        refreshTokenService.cleanUpStaleTokens();

        assertThat(refreshTokenRepository.findByTokenHash(sha256(expiredLongAgo))).isEmpty();
        assertThat(refreshTokenRepository.findByTokenHash(sha256(revokedLongAgo))).isEmpty();
        assertThat(refreshTokenRepository.findByTokenHash(sha256(expiredRecently))).isPresent();
        assertThat(refreshTokenRepository.findByTokenHash(sha256(revokedRecently))).isPresent();
        assertThat(refreshTokenRepository.findByTokenHash(sha256(liveOld))).isPresent();
        assertThat(refreshTokenRepository.findByTokenHash(sha256(liveNew))).isPresent();
    }

    @Test
    void liveTokenStillRotatesAfterCleanup() throws Exception {
        UserAccount user = freshUser();
        String live = refreshTokenService.issue(user);

        refreshTokenService.cleanUpStaleTokens();

        refresh(live).andExpect(status().isOk());
    }

    @Test
    void tokenIsNotExpiredAtTheExactExpiryInstant() {
        Instant expiresAt = Instant.parse("2026-01-01T00:00:00Z");
        RefreshToken token = new RefreshToken("hash", null, expiresAt.minus(14, ChronoUnit.DAYS), expiresAt);

        assertThat(token.isExpired(expiresAt.minusMillis(1))).isFalse();
        assertThat(token.isExpired(expiresAt)).isFalse();
        assertThat(token.isExpired(expiresAt.plusMillis(1))).isTrue();
    }

    private org.springframework.test.web.servlet.ResultActions refresh(String rawToken) throws Exception {
        return mockMvc.perform(post("/api/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + rawToken + "\"}"));
    }

    /** 서비스와 같은 방식(SHA-256 hex)으로 해시만 저장하고 원문을 돌려준다. */
    private String store(UserAccount user, Instant issuedAt, Instant expiresAt, boolean revoked) {
        String rawToken = "fixture-refresh-" + UUID.randomUUID();
        RefreshToken token = new RefreshToken(sha256(rawToken), user, issuedAt, expiresAt);
        if (revoked) {
            token.revoke();
        }
        refreshTokenRepository.save(token);
        return rawToken;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** 테스트 DB를 다른 테스트와 함께 쓰므로 admin 대신 이 테스트만 쓰는 계정을 만든다. */
    private UserAccount freshUser() {
        String username = "refreshexp-" + UUID.randomUUID().toString().substring(0, 8);
        return userAccountRepository.save(new UserAccount(
                username, passwordEncoder.encode("refresh-expiry-password"), UserRole.ANALYST, "refresh expiry test"));
    }
}
