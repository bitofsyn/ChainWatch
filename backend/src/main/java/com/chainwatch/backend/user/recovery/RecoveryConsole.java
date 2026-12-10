package com.chainwatch.backend.user.recovery;

interface RecoveryConsole {
    String readLine(String prompt);

    char[] readPassword(String prompt);

    void print(String message);
}
