package com.chainwatch.backend.auth.exception;

/** 인증은 유효하지만 비밀번호 변경 요청의 현재 비밀번호가 일치하지 않는다. */
public class CurrentPasswordMismatchException extends RuntimeException {

    public CurrentPasswordMismatchException() {
        super("현재 비밀번호가 올바르지 않습니다.");
    }
}
