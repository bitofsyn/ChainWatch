package com.chainwatch.backend.auth.reset;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chainwatch.backend.audit.service.AuditLogService;
import com.chainwatch.backend.user.repository.UserAccountRepository;
import com.chainwatch.backend.user.service.PasswordFingerprintService;
import com.chainwatch.backend.user.service.UserService;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** 로그인 없이 부를 수 있는 재설정 요청이 요청·감사 로그 행을 끝없이 쌓지 못하게 하는 한도. */
@ExtendWith(MockitoExtension.class)
class PasswordResetRequestLimitTest {

    @Mock private PasswordResetRequestRepository requests;
    @Mock private UserAccountRepository users;
    @Mock private PasswordFingerprintService fingerprints;
    @Mock private UserService userService;
    @Mock private AuditLogService audit;

    private PasswordResetRequestService service;

    @BeforeEach
    void setUp() {
        service = new PasswordResetRequestService(requests, users, fingerprints, userService, audit);
        when(fingerprints.fingerprint(anyString())).thenReturn("lookup");
    }

    @Test
    void requestsWithoutAKnownAddressShareOneLimit() {
        when(requests.countByClientIpIsNullAndCreatedAtAfter(any()))
                .thenReturn((long) PasswordResetRequestService.MAX_PER_SOURCE_PER_HOUR);

        service.submit("someone", null);

        verify(requests, never()).save(any());
        verify(audit, never()).record(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void totalRequestsPerHourAreCappedWhateverTheAddressOrUsername() {
        when(requests.countByCreatedAtAfter(any()))
                .thenReturn((long) PasswordResetRequestService.MAX_TOTAL_PER_HOUR);

        service.submit("someone", "192.0.2.77");

        verify(requests, never()).save(any());
    }

    @Test
    void requestUnderEveryLimitIsRecorded() {
        when(users.findByUsername("someone")).thenReturn(Optional.empty());

        service.submit("someone", "192.0.2.77");

        verify(requests).save(any());
    }
}
