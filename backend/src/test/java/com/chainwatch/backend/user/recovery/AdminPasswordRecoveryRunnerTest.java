package com.chainwatch.backend.user.recovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.context.ConfigurableApplicationContext;

class AdminPasswordRecoveryRunnerTest {

    @Test
    void readsPasswordInteractivelyAndClearsBothBuffers() throws Exception {
        AdminPasswordRecoveryService service = mock(AdminPasswordRecoveryService.class);
        RecoveryConsole console = mock(RecoveryConsole.class);
        ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
        char[] password = "Secret-Password!2".toCharArray();
        char[] confirmation = "Secret-Password!2".toCharArray();
        when(console.readLine("복구할 ADMIN 사용자명: ")).thenReturn("admin");
        when(console.readPassword("새 비밀번호: ")).thenReturn(password);
        when(console.readPassword("새 비밀번호 확인: ")).thenReturn(confirmation);
        when(service.recover("admin", password))
                .thenReturn(new AdminPasswordRecoveryService.RecoveryResult("admin", 3));

        new AdminPasswordRecoveryRunner(service, console, context)
                .run(new DefaultApplicationArguments(new String[0]));

        assertThat(password).containsOnly('\0');
        assertThat(confirmation).containsOnly('\0');
        verify(console).print("관리자 'admin' 복구 완료 (Refresh Token 폐기: 3개)");
        verify(context).close();
    }
}
