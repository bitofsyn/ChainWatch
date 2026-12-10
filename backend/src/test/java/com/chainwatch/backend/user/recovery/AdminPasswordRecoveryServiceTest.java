package com.chainwatch.backend.user.recovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chainwatch.backend.audit.repository.AuditLogRepository;
import com.chainwatch.backend.auth.exception.InvalidRefreshTokenException;
import com.chainwatch.backend.auth.service.RefreshTokenService;
import com.chainwatch.backend.security.JwtTokenProvider;
import com.chainwatch.backend.user.domain.UserAccount;
import com.chainwatch.backend.user.domain.UserRole;
import com.chainwatch.backend.user.repository.PasswordGlobalStatRepository;
import com.chainwatch.backend.user.repository.PasswordHistoryRepository;
import com.chainwatch.backend.user.repository.UserAccountRepository;
import com.chainwatch.backend.user.service.PasswordChangeService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.kafka.admin.auto-create=false",
        "spring.kafka.listener.auto-startup=false",
        "chainwatch.kafka-enabled=false"
})
@Transactional
class AdminPasswordRecoveryServiceTest {

    @Autowired AdminPasswordRecoveryService recovery;
    @Autowired PasswordChangeService passwordChanges;
    @Autowired RefreshTokenService refreshTokens;
    @Autowired UserAccountRepository users;
    @Autowired PasswordHistoryRepository history;
    @Autowired PasswordGlobalStatRepository stats;
    @Autowired AuditLogRepository auditLogs;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtTokenProvider jwtTokens;

    @Test
    void recoversOnlyTargetAdminAndRevokesBothTokenKinds() {
        UserAccount admin = passwordChanges.create(
                "recovery-admin", "Old-Recovery-Password!1", UserRole.ADMIN, "Recovery Admin");
        UserAccount other = passwordChanges.create(
                "recovery-other", "Other-Password!1", UserRole.ANALYST, "Other User");
        String oldRefreshToken = refreshTokens.issue(admin);
        String oldAccessToken = jwtTokens.createToken(
                admin.getUsername(), List.of(admin.getRole().authority()), admin.getAccessTokenVersion());
        String otherHash = other.getPasswordHash();

        AdminPasswordRecoveryService.RecoveryResult result = recovery.recover(
                admin.getUsername(), "New-Recovery-Password!2".toCharArray());

        UserAccount recovered = users.findByUsername(admin.getUsername()).orElseThrow();
        assertThat(result.revokedRefreshTokens()).isEqualTo(1);
        assertThat(encoder.matches("New-Recovery-Password!2", recovered.getPasswordHash())).isTrue();
        assertThat(recovered.getAccessTokenVersion()).isEqualTo(1L);
        assertThat(jwtTokens.parse(oldAccessToken).orElseThrow().accessTokenVersion())
                .isNotEqualTo(recovered.getAccessTokenVersion());
        assertThatThrownBy(() -> refreshTokens.rotate(oldRefreshToken))
                .isInstanceOf(InvalidRefreshTokenException.class);
        assertThat(users.findByUsername(other.getUsername()).orElseThrow().getPasswordHash()).isEqualTo(otherHash);

        assertThat(auditLogs.findAll()).anySatisfy(entry -> {
            assertThat(entry.getActor()).isEqualTo("server-operator-cli");
            assertThat(entry.getAction()).isEqualTo("ADMIN_PASSWORD_RECOVERY");
            assertThat(entry.getTargetId()).isEqualTo(admin.getUsername());
            assertThat(entry.getDetail()).doesNotContain("New-Recovery-Password!2");
        });
        assertThat(history.findRecentEnded(admin.getId(), org.springframework.data.domain.PageRequest.of(0, 10)))
                .isNotEmpty();
        assertThat(stats.findAll()).isNotEmpty();
    }

    @Test
    void rejectsNonAdminWithoutChangingPassword() {
        UserAccount analyst = passwordChanges.create(
                "recovery-analyst", "Analyst-Password!1", UserRole.ANALYST, "Analyst");
        String oldHash = analyst.getPasswordHash();

        assertThatThrownBy(() -> recovery.recover(
                analyst.getUsername(), "New-Analyst-Password!2".toCharArray()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADMIN");

        assertThat(users.findByUsername(analyst.getUsername()).orElseThrow().getPasswordHash()).isEqualTo(oldHash);
        assertThat(auditLogs.findAll()).noneMatch(entry ->
                "ADMIN_PASSWORD_RECOVERY".equals(entry.getAction())
                        && analyst.getUsername().equals(entry.getTargetId()));
    }
}
