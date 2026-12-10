package com.chainwatch.backend.user.recovery;

import java.util.Arrays;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** 명령행 인자를 사용하지 않고 TTY에서만 비밀값을 읽는 일회성 실행기. */
@Component
@Profile("admin-recovery")
@ConditionalOnProperty(prefix = "chainwatch.admin-recovery", name = "enabled", havingValue = "true")
@Order(Ordered.LOWEST_PRECEDENCE)
public class AdminPasswordRecoveryRunner implements ApplicationRunner {

    private final AdminPasswordRecoveryService recoveryService;
    private final RecoveryConsole console;
    private final ConfigurableApplicationContext context;

    public AdminPasswordRecoveryRunner(AdminPasswordRecoveryService recoveryService, RecoveryConsole console,
            ConfigurableApplicationContext context) {
        this.recoveryService = recoveryService;
        this.console = console;
        this.context = context;
    }

    @Override
    public void run(ApplicationArguments args) {
        char[] password = null;
        char[] confirmation = null;
        try {
            String username = console.readLine("복구할 ADMIN 사용자명: ");
            password = console.readPassword("새 비밀번호: ");
            confirmation = console.readPassword("새 비밀번호 확인: ");
            if (password == null || confirmation == null || !Arrays.equals(password, confirmation)) {
                throw new IllegalArgumentException("비밀번호 확인값이 일치하지 않습니다.");
            }
            AdminPasswordRecoveryService.RecoveryResult result = recoveryService.recover(username, password);
            console.print("관리자 '" + result.username() + "' 복구 완료 (Refresh Token 폐기: "
                    + result.revokedRefreshTokens() + "개)");
        } finally {
            if (password != null) {
                Arrays.fill(password, '\0');
            }
            if (confirmation != null) {
                Arrays.fill(confirmation, '\0');
            }
            context.close();
        }
    }
}
