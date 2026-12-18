package com.chainwatch.backend.auth.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 길이 상한은 인증 전 요청이 큰 입력으로 해시·조회 비용을 키우지 못하게 하는 용도다. */
public record LoginRequest(
        @NotBlank @Size(max = 100) String username,
        @NotBlank @Size(max = 200) String password
) {
}
