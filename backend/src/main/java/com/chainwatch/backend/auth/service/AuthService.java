package com.chainwatch.backend.auth.service;

import com.chainwatch.backend.auth.demo.DemoAccountRunner;
import com.chainwatch.backend.auth.demo.DemoDataService;
import com.chainwatch.backend.auth.demo.DemoLoginProperties;
import com.chainwatch.backend.audit.service.AuditLogService;
import com.chainwatch.backend.auth.api.LoginRequest;
import com.chainwatch.backend.auth.api.LoginResponse;
import com.chainwatch.backend.auth.api.PasswordChangeRequest;
import com.chainwatch.backend.auth.api.UserSummary;
import com.chainwatch.backend.auth.exception.AuthenticationRequiredException;
import com.chainwatch.backend.auth.exception.CurrentPasswordMismatchException;
import com.chainwatch.backend.auth.exception.InvalidCredentialsException;
import com.chainwatch.backend.auth.exception.InvalidRefreshTokenException;
import com.chainwatch.backend.security.JwtTokenProvider;
import com.chainwatch.backend.user.domain.UserAccount;
import com.chainwatch.backend.user.repository.UserAccountRepository;
import com.chainwatch.backend.user.service.PasswordChangeService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * DB(user_accounts) 기반 인증. 로그인 시 액세스 JWT + 회전식 리프레시 토큰을 발급한다.
 * 비활성 계정·미존재 계정·비밀번호 불일치는 모두 동일한 401로 응답해 사용자 열거를 막는다.
 */
@Service
public class AuthService {

    private static final String AUDIT_ACTION_LOGIN_SUCCESS = "LOGIN_SUCCESS";
    private static final String AUDIT_ACTION_LOGIN_FAILURE = "LOGIN_FAILURE";
    private static final String AUDIT_ACTION_LOGOUT = "LOGOUT";
    private static final String AUDIT_ACTION_PASSWORD_CHANGE = "PASSWORD_CHANGE";
    private static final String AUDIT_TARGET_TYPE_AUTH = "AUTH";

    private final UserAccountRepository userAccountRepository;
    private final JwtTokenProvider jwtTokenProvider;
    private final RefreshTokenService refreshTokenService;
    private final PasswordEncoder passwordEncoder;
    private final AuditLogService auditLogService;
    private final PasswordChangeService passwordChangeService;
    private final DemoLoginProperties demoLoginProperties;
    private final DemoDataService demoDataService;
    /** 계정이 없을 때 대신 비교하는 해시. 실제 계정과 같은 인코더로 만들어 계산량이 같다. */
    private final String absentAccountHash;

    public AuthService(
            UserAccountRepository userAccountRepository,
            JwtTokenProvider jwtTokenProvider,
            RefreshTokenService refreshTokenService,
            PasswordEncoder passwordEncoder,
            AuditLogService auditLogService,
            PasswordChangeService passwordChangeService,
            DemoLoginProperties demoLoginProperties,
            DemoDataService demoDataService
    ) {
        this.demoDataService = demoDataService;
        this.userAccountRepository = userAccountRepository;
        this.jwtTokenProvider = jwtTokenProvider;
        this.refreshTokenService = refreshTokenService;
        this.passwordEncoder = passwordEncoder;
        this.auditLogService = auditLogService;
        this.passwordChangeService = passwordChangeService;
        this.demoLoginProperties = demoLoginProperties;
        this.absentAccountHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    /** noRollbackFor: 로그인 실패 시에도 LOGIN_FAILURE 감사 기록은 커밋되어야 한다. */
    @Transactional(noRollbackFor = InvalidCredentialsException.class)
    public LoginResponse login(LoginRequest request) {
        Optional<UserAccount> found = userAccountRepository.findLockedByUsername(request.username());
        // 계정 상태와 관계없이 비밀번호 비교를 항상 한 번 수행해 모든 실패가 같은 과정을 거치게 한다.
        boolean passwordMatches = passwordEncoder.matches(
                request.password(), found.map(UserAccount::getPasswordHash).orElse(absentAccountHash));
        if (found.isEmpty() || !found.get().isActive() || !passwordMatches) {
            String reason = found.isPresent() && !found.get().isActive()
                    ? "Account is disabled"
                    : "Invalid username or password";
            auditLogService.record(request.username(), null, AUDIT_ACTION_LOGIN_FAILURE,
                    AUDIT_TARGET_TYPE_AUTH, request.username(), reason);
            throw new InvalidCredentialsException();
        }

        UserAccount user = found.get();
        passwordChangeService.enrollLegacy(user.getId(), request.password());
        user.markLogin(Instant.now());
        String accessToken = jwtTokenProvider.createToken(
                user.getUsername(), List.of(user.getRole().authority()), user.getAccessTokenVersion());
        String refreshToken = refreshTokenService.issue(user);
        auditLogService.record(user.getUsername(), user.getRole().authority(), AUDIT_ACTION_LOGIN_SUCCESS,
                AUDIT_TARGET_TYPE_AUTH, user.getUsername(), "Login succeeded");
        return LoginResponse.bearer(
                accessToken, jwtTokenProvider.expirationSeconds(), refreshToken, UserSummary.from(user));
    }

    /**
     * 둘러보기 로그인. 비밀번호 없이 데모 계정(조회자 또는 분석가)의 세션을 발급한다.
     * 데모가 꺼져 있거나 계정이 준비되지 않았으면 일반 로그인 실패와 같은 응답을 준다.
     */
    @Transactional(noRollbackFor = InvalidCredentialsException.class)
    public LoginResponse demoLogin(String requestedRole) {
        String username = "ANALYST".equalsIgnoreCase(requestedRole)
                ? DemoAccountRunner.ANALYST_USERNAME
                : "VIEWER".equalsIgnoreCase(requestedRole) ? DemoAccountRunner.VIEWER_USERNAME : null;
        // 체험 데이터가 준비되지 않았으면 세션을 내주지 않는다. 체험 세션이 운영 데이터를 보게 되는 일을 막는다.
        Optional<UserAccount> found = username == null || !demoLoginProperties.loginEnabled()
                || !demoDataService.isAvailable()
                ? Optional.empty()
                : userAccountRepository.findLockedByUsername(username);
        if (found.isEmpty() || !found.get().isActive()) {
            throw new InvalidCredentialsException();
        }

        UserAccount user = found.get();
        user.markLogin(Instant.now());
        String accessToken = jwtTokenProvider.createToken(
                user.getUsername(), List.of(user.getRole().authority()), user.getAccessTokenVersion());
        String refreshToken = refreshTokenService.issue(user);
        // 방문자 체험은 운영 감사 로그에 남기지 않는다(관리자 감사 로그 화면에 섞이지 않게).
        return LoginResponse.bearer(
                accessToken, jwtTokenProvider.expirationSeconds(), refreshToken, UserSummary.from(user));
    }

    /** 리프레시 토큰 회전 후 새 액세스+리프레시 쌍을 반환한다.
     * noRollbackFor: 재사용 감지 시 하위 서비스가 남긴 세션 폐기·감사 기록을 보존한다. */
    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public LoginResponse refresh(String rawRefreshToken) {
        RefreshTokenService.RotationResult rotation = refreshTokenService.rotate(rawRefreshToken);
        UserAccount user = rotation.user();
        String accessToken = jwtTokenProvider.createToken(
                user.getUsername(), List.of(user.getRole().authority()), user.getAccessTokenVersion());
        return LoginResponse.bearer(
                accessToken, jwtTokenProvider.expirationSeconds(), rotation.newRefreshToken(), UserSummary.from(user));
    }

    /** 제시된 리프레시 토큰만 폐기한다(다른 브라우저 세션은 유지). */
    @Transactional
    public void logout(String rawRefreshToken, String principalName) {
        refreshTokenService.revoke(rawRefreshToken);
        if (principalName != null && !DemoAccountRunner.isDemoAccount(principalName)) {
            auditLogService.record(AUDIT_ACTION_LOGOUT, AUDIT_TARGET_TYPE_AUTH, principalName, "Logout");
        }
    }

    @Transactional(readOnly = true)
    public UserSummary me(String principalName) {
        return UserSummary.from(requireActiveUser(principalName));
    }

    /** 본인 비밀번호 변경. 현재 비밀번호 검증 후 전체 세션(리프레시 토큰)을 폐기한다. */
    @Transactional
    public void changePassword(String principalName, PasswordChangeRequest request) {
        UserAccount user = userAccountRepository.findLockedByUsername(principalName)
                .filter(UserAccount::isActive)
                .orElseThrow(AuthenticationRequiredException::new);
        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw new CurrentPasswordMismatchException();
        }
        passwordChangeService.changePassword(user.getId(), request.newPassword());
        user.completePasswordChange();
        user.invalidateAccessTokens();
        refreshTokenService.revokeAllForUser(user);
        auditLogService.record(AUDIT_ACTION_PASSWORD_CHANGE, AUDIT_TARGET_TYPE_AUTH, user.getUsername(),
                "Password changed by owner; all sessions revoked");
    }

    private UserAccount requireActiveUser(String principalName) {
        if (principalName == null || principalName.isBlank()) {
            throw new AuthenticationRequiredException();
        }
        return userAccountRepository.findByUsername(principalName)
                .filter(UserAccount::isActive)
                .orElseThrow(AuthenticationRequiredException::new);
    }
}
