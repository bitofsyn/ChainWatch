package com.chainwatch.backend.user.recovery;

import com.chainwatch.backend.audit.service.AuditLogService;
import com.chainwatch.backend.auth.service.RefreshTokenService;
import com.chainwatch.backend.common.exception.ResourceNotFoundException;
import com.chainwatch.backend.user.domain.UserAccount;
import com.chainwatch.backend.user.domain.UserRole;
import com.chainwatch.backend.user.repository.UserAccountRepository;
import com.chainwatch.backend.user.service.PasswordChangeService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** HTTP 인증을 사용할 수 없을 때 서버 콘솔에서 ADMIN 계정 하나만 복구한다. */
@Service
public class AdminPasswordRecoveryService {

    private static final String AUDIT_ACTOR = "server-operator-cli";

    private final UserAccountRepository users;
    private final PasswordChangeService passwordChanges;
    private final RefreshTokenService refreshTokens;
    private final AuditLogService auditLogs;

    public AdminPasswordRecoveryService(UserAccountRepository users, PasswordChangeService passwordChanges,
            RefreshTokenService refreshTokens, AuditLogService auditLogs) {
        this.users = users;
        this.passwordChanges = passwordChanges;
        this.refreshTokens = refreshTokens;
        this.auditLogs = auditLogs;
    }

    /** 비밀번호·이력·지문·토큰·감사 기록을 한 트랜잭션으로 원자적으로 변경한다. */
    @Transactional
    public RecoveryResult recover(String username, char[] rawPassword) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("관리자 사용자명을 입력해야 합니다.");
        }
        if (rawPassword == null || rawPassword.length == 0) {
            throw new IllegalArgumentException("새 비밀번호를 입력해야 합니다.");
        }

        UserAccount locked = users.findLockedByUsername(username.trim())
                .orElseThrow(() -> new ResourceNotFoundException("관리자 계정을 찾을 수 없습니다."));
        if (locked.getRole() != UserRole.ADMIN) {
            throw new IllegalArgumentException("ADMIN 역할의 계정만 복구할 수 있습니다.");
        }

        UserAccount changed = passwordChanges.changePassword(locked.getId(), new String(rawPassword));
        // CLI에는 운영자가 확정 비밀번호를 직접 입력하므로 임시 비밀번호 강제 변경 상태를 해제한다.
        changed.completePasswordChange();
        changed.invalidateAccessTokens();
        // bulk revoke는 flush 후 영속성 컨텍스트를 비우므로 버전 증가를 먼저 반영한다.
        int revokedRefreshTokens = refreshTokens.revokeAllForUser(changed);
        auditLogs.record(AUDIT_ACTOR, "SERVER_OPERATOR", "ADMIN_PASSWORD_RECOVERY", "USER",
                changed.getUsername(), "Administrator password recovered from local CLI; revoked "
                        + revokedRefreshTokens + " refresh tokens and invalidated prior access tokens");
        return new RecoveryResult(changed.getUsername(), revokedRefreshTokens);
    }

    public record RecoveryResult(String username, int revokedRefreshTokens) {
    }
}
