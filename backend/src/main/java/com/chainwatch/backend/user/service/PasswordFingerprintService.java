package com.chainwatch.backend.user.service;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 비교용 HMAC 지문. 인증에는 절대로 사용하지 않는다. */
@Component
public class PasswordFingerprintService {
    private static final Logger log = LoggerFactory.getLogger(PasswordFingerprintService.class);
    /** application.yml에 들어 있는 로컬 개발용 기본값. 공개 저장소에 노출된 값이다. */
    private static final String DEFAULT_DEV_PEPPER = "chainwatch-local-development-pepper-change-before-deployment";

    private final SecretKeySpec key;

    public PasswordFingerprintService(
            @Value("${chainwatch.security.password-pepper}") String pepper,
            @Value("${chainwatch.security.jwt-enabled:false}") boolean jwtEnabled) {
        if (pepper == null || pepper.length() < 32) {
            throw new IllegalArgumentException("CHAINWATCH_PASSWORD_PEPPER must contain at least 32 characters");
        }
        if (jwtEnabled && DEFAULT_DEV_PEPPER.equals(pepper)) {
            // 기동을 막지는 않는다. 이미 이 값으로 지문을 저장한 환경에서 값을 바꾸면 비밀번호 변경이 실패한다.
            log.warn("chainwatch.security.password-pepper is still the built-in development default, which is "
                    + "public. With it, stored password fingerprints can be brute-forced far faster than the "
                    + "password hashes. Set CHAINWATCH_PASSWORD_PEPPER before creating accounts on a new "
                    + "deployment.");
        }
        this.key = new SecretKeySpec(pepper.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    public String fingerprint(String password) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return HexFormat.of().formatHex(mac.doFinal(password.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException exception) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", exception);
        }
    }
}
