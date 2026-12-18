package com.chainwatch.backend.auth.reset;

import com.chainwatch.backend.audit.service.AuditLogService;
import com.chainwatch.backend.common.exception.ConflictException;
import com.chainwatch.backend.common.exception.ResourceNotFoundException;
import com.chainwatch.backend.user.api.PasswordResetRequest;
import com.chainwatch.backend.user.api.UserCreateResponse;
import com.chainwatch.backend.user.domain.UserAccount;
import com.chainwatch.backend.user.repository.UserAccountRepository;
import com.chainwatch.backend.user.service.PasswordFingerprintService;
import com.chainwatch.backend.user.service.UserService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PasswordResetRequestService {
    static final int MAX_PER_ACCOUNT_PER_HOUR = 3;
    static final int MAX_PER_SOURCE_PER_HOUR = 20;
    static final int MAX_TOTAL_PER_HOUR = 500;

    private final PasswordResetRequestRepository requests;
    private final UserAccountRepository users;
    private final PasswordFingerprintService fingerprints;
    private final UserService userService;
    private final AuditLogService audit;

    public PasswordResetRequestService(PasswordResetRequestRepository requests, UserAccountRepository users,
            PasswordFingerprintService fingerprints, UserService userService, AuditLogService audit) {
        this.requests = requests; this.users = users; this.fingerprints = fingerprints;
        this.userService = userService; this.audit = audit;
    }

    @Transactional
    public void submit(String username, String clientIp) {
        String normalized = username.trim().toLowerCase(Locale.ROOT);
        String lookup = fingerprints.fingerprint("password-reset:" + normalized);
        Instant window = Instant.now().minus(1, ChronoUnit.HOURS);
        // 주소를 알 수 없는 요청은 한 묶음으로 센다. 전체 상한은 주소·아이디를 바꿔 가며 보내는 요청이
        // 요청·감사 로그 행을 끝없이 쌓지 못하게 하는 마지막 한도다(관리자의 직접 재설정은 영향받지 않는다).
        long fromSameSource = clientIp != null
                ? requests.countByClientIpAndCreatedAtAfter(clientIp, window)
                : requests.countByClientIpIsNullAndCreatedAtAfter(window);
        if (requests.countByLookupFingerprintAndCreatedAtAfter(lookup, window) >= MAX_PER_ACCOUNT_PER_HOUR
                || fromSameSource >= MAX_PER_SOURCE_PER_HOUR
                || requests.countByCreatedAtAfter(window) >= MAX_TOTAL_PER_HOUR) {
            return; // 외부 응답은 항상 동일하게 유지한다.
        }
        UserAccount user = users.findByUsername(username.trim()).filter(UserAccount::isActive).orElse(null);
        if (user != null) {
            // 사용자 행 잠금으로 같은 계정의 동시 요청을 직렬화한다. 별도 DB 제약 없이 기존 데이터와 호환된다.
            user = users.findLockedById(user.getId()).filter(UserAccount::isActive).orElse(null);
            if (user != null) {
                Instant now = Instant.now();
                requests.expirePendingForUser(
                        user.getId(), now, PasswordResetStatus.PENDING, PasswordResetStatus.EXPIRED);
                if (requests.existsByUserIdAndStatusAndExpiresAtAfter(
                        user.getId(), PasswordResetStatus.PENDING, now)) {
                    return;
                }
            }
        }
        requests.save(new PasswordResetRequestEntity(user, lookup, clientIp, Instant.now()));
        audit.record("PASSWORD_RESET_REQUESTED", "AUTH", lookup, "Password reset request received");
    }

    @Transactional
    public List<PasswordResetDtos.View> list() {
        requests.expirePending(Instant.now(), PasswordResetStatus.PENDING, PasswordResetStatus.EXPIRED);
        return requests.findReviewable().stream().map(PasswordResetDtos.View::from).toList();
    }

    @Transactional
    public PasswordResetDtos.Approval approve(Long id, String actor) {
        // submit()과 동일하게 사용자 → 요청 순서로 잠가 교착을 방지한다.
        Long userId = requests.findUserId(id)
                .orElseThrow(() -> new ResourceNotFoundException("비밀번호 초기화 요청을 찾을 수 없습니다."));
        users.findLockedById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("사용자를 찾을 수 없습니다."));
        PasswordResetRequestEntity request = requirePending(id);
        UserCreateResponse result = userService.resetPasswordForApprovedRequest(
                request.getUser().getId(), new PasswordResetRequest(null), request.getId());
        request.approve(actor, Instant.now());
        // 같은 트랜잭션의 벌크 CANCELLED 갱신 뒤에도 승인 대상의 상태 변경이 반드시 DB에 반영되게 한다.
        requests.saveAndFlush(request);
        audit.record("PASSWORD_RESET_REQUEST_APPROVED", "USER", request.getUser().getUsername(),
                "Identity verified by administrator; temporary password issued once");
        return new PasswordResetDtos.Approval(PasswordResetDtos.View.from(request), result.initialPassword());
    }

    @Transactional
    public PasswordResetDtos.View reject(Long id, String actor, String note) {
        PasswordResetRequestEntity request = requirePending(id);
        request.reject(actor, note, Instant.now());
        audit.record("PASSWORD_RESET_REQUEST_REJECTED", "USER", request.getUser().getUsername(), "Request rejected");
        return PasswordResetDtos.View.from(request);
    }

    private PasswordResetRequestEntity requirePending(Long id) {
        PasswordResetRequestEntity request = requests.findLocked(id)
                .orElseThrow(() -> new ResourceNotFoundException("비밀번호 초기화 요청을 찾을 수 없습니다."));
        if (request.getStatus() != PasswordResetStatus.PENDING) throw new ConflictException("이미 처리된 요청입니다.");
        if (request.getExpiresAt().isBefore(Instant.now())) {
            request.expire();
            throw new ConflictException("만료된 요청입니다.");
        }
        return request;
    }
}
