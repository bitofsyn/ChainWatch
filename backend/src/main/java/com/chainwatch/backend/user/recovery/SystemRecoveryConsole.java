package com.chainwatch.backend.user.recovery;

import java.io.Console;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("admin-recovery")
@ConditionalOnProperty(prefix = "chainwatch.admin-recovery", name = "enabled", havingValue = "true")
class SystemRecoveryConsole implements RecoveryConsole {

    private final Console console;

    SystemRecoveryConsole() {
        this.console = System.console();
        if (console == null) {
            throw new IllegalStateException("관리자 복구는 대화형 TTY 콘솔에서만 실행할 수 있습니다.");
        }
    }

    @Override
    public String readLine(String prompt) {
        return console.readLine("%s", prompt);
    }

    @Override
    public char[] readPassword(String prompt) {
        return console.readPassword("%s", prompt);
    }

    @Override
    public void print(String message) {
        console.printf("%s%n", message);
    }
}
