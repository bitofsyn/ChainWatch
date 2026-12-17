package com.chainwatch.backend.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chainwatch.backend.audit.service.AuditLogService;
import com.chainwatch.backend.auth.api.LoginRequest;
import com.chainwatch.backend.auth.demo.DemoDataService;
import com.chainwatch.backend.auth.demo.DemoLoginProperties;
import com.chainwatch.backend.auth.exception.InvalidCredentialsException;
import com.chainwatch.backend.security.JwtTokenProvider;
import com.chainwatch.backend.user.domain.UserAccount;
import com.chainwatch.backend.user.repository.UserAccountRepository;
import com.chainwatch.backend.user.service.PasswordChangeService;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

class AuthServiceLoginTest {

    private static final String CORRECT_PASSWORD = "Correct-password-123!";

    private final UserAccountRepository accounts = mock(UserAccountRepository.class);
    private final PasswordEncoder encoder = spy(PasswordEncoderFactories.createDelegatingPasswordEncoder());
    private final AuthService service = new AuthService(accounts, mock(JwtTokenProvider.class),
            mock(RefreshTokenService.class), encoder, mock(AuditLogService.class),
            mock(PasswordChangeService.class), new DemoLoginProperties(false, 0, 0), mock(DemoDataService.class));

    /** 실패한 로그인은 계정 상태와 관계없이 같은 비용의 비밀번호 비교를 한 번 거친다. */
    @Test
    void everyFailureComparesPasswordOnceWithSameCost() {
        String storedHash = encoder.encode(CORRECT_PASSWORD);
        register("active", true, storedHash);
        register("disabled", false, storedHash);

        // "{bcrypt}$2a$10$": 알고리즘과 계산 비용까지 같아야 한다.
        String costPrefix = storedHash.substring(0, 15);
        assertThat(costPrefix).startsWith("{bcrypt}");
        assertThat(comparedHash("active", "wrong")).isEqualTo(storedHash);
        assertThat(comparedHash("disabled", CORRECT_PASSWORD)).isEqualTo(storedHash);
        assertThat(comparedHash("missing", "wrong")).startsWith(costPrefix);
    }

    private void register(String username, boolean active, String hash) {
        UserAccount account = mock(UserAccount.class);
        when(account.isActive()).thenReturn(active);
        when(account.getPasswordHash()).thenReturn(hash);
        when(accounts.findLockedByUsername(username)).thenReturn(Optional.of(account));
    }

    private String comparedHash(String username, String password) {
        clearInvocations(encoder);
        assertThatThrownBy(() -> service.login(new LoginRequest(username, password)))
                .isInstanceOf(InvalidCredentialsException.class);
        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(encoder, times(1)).matches(eq(password), hash.capture());
        return hash.getValue();
    }
}
