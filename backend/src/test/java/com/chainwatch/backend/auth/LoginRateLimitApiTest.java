package com.chainwatch.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chainwatch.backend.audit.domain.AuditLog;
import com.chainwatch.backend.audit.repository.AuditLogRepository;
import com.chainwatch.backend.auth.ratelimit.InMemoryLoginAttemptStore;
import com.chainwatch.backend.auth.ratelimit.LoginAttemptStore;
import com.chainwatch.backend.common.web.ClientIpResolver;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Redis 없이 실행하는 구성에서 로그인 제한을 요청 경로 전체로 확인한다. */
@SpringBootTest(properties = {
        "chainwatch.security.jwt-enabled=true",
        "chainwatch.security.jwt-secret=test-secret-key-for-login-rate-limit-tests-0123456789",
        "chainwatch.security.proxy-secret=test-proxy-secret",
        "chainwatch.infra.redis-enabled=false"
})
@AutoConfigureMockMvc
class LoginRateLimitApiTest {

    @Autowired MockMvc mvc;
    @Autowired LoginAttemptStore store;
    @Autowired AuditLogRepository auditLogs;

    @Test
    void limitsFailuresWithSameResponseForExistingAndMissingAccounts() throws Exception {
        assertThat(store).isInstanceOf(InMemoryLoginAttemptStore.class);
        for (String username : new String[]{"admin", "no-such-account"}) {
            for (int i = 0; i < 5; i++) {
                login(username, "wrong", "198.51.100.10").andExpect(status().isUnauthorized());
            }
            // 맞는 비밀번호여도 같은 응답이어야 제한 중에 비밀번호가 맞았는지 알 수 없다.
            login(username, "chainwatch", "198.51.100.10")
                    .andExpect(status().isTooManyRequests())
                    .andExpect(header().exists("Retry-After"))
                    .andExpect(jsonPath("$.code").value("LOGIN_RATE_LIMITED"))
                    .andExpect(jsonPath("$.message").value("Too many login attempts. Try again later"));
        }
        login("admin", "chainwatch", "198.51.100.11").andExpect(status().isOk());

        List<AuditLog> limited = auditLogs.findAll().stream()
                .filter(entry -> "LOGIN_RATE_LIMITED".equals(entry.getAction())
                        && "198.51.100.10".equals(entry.getClientIp())).toList();
        assertThat(limited).extracting(AuditLog::getActor).containsExactlyInAnyOrder("admin", "no-such-account");
    }

    @Test
    void forgedHeadersDoNotResetTheLimit() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(forged("198.51.100.20", i)).andExpect(status().isUnauthorized());
        }
        mvc.perform(forged("198.51.100.20", 99)).andExpect(status().isTooManyRequests());
    }

    @Test
    void visitorsBehindWorkerAreLimitedSeparately() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(viaWorker("198.51.100.30", "wrong")).andExpect(status().isUnauthorized());
        }
        mvc.perform(viaWorker("198.51.100.30", "chainwatch")).andExpect(status().isTooManyRequests());
        mvc.perform(viaWorker("198.51.100.31", "chainwatch")).andExpect(status().isOk());
    }

    private ResultActions login(String username, String password, String cloudflareIp) throws Exception {
        return mvc.perform(body(username, password).header("CF-Connecting-IP", cloudflareIp));
    }

    private static MockHttpServletRequestBuilder forged(String cloudflareIp, int attempt) {
        String fake = "203.0.113." + attempt;
        return body("admin", "wrong")
                .header("CF-Connecting-IP", cloudflareIp)
                .header("X-Forwarded-For", fake)
                .header("X-Real-IP", fake)
                .header(ClientIpResolver.PROXY_CLIENT_IP_HEADER, fake)
                .header(ClientIpResolver.PROXY_SECRET_HEADER, "guess-" + attempt);
    }

    private static MockHttpServletRequestBuilder viaWorker(String visitorIp, String password) {
        return body("admin", password)
                .header("CF-Connecting-IP", "2a06:98c0:3600::103")
                .header(ClientIpResolver.PROXY_CLIENT_IP_HEADER, visitorIp)
                .header(ClientIpResolver.PROXY_SECRET_HEADER, "test-proxy-secret");
    }

    private static MockHttpServletRequestBuilder body(String username, String password) {
        return post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}");
    }
}
