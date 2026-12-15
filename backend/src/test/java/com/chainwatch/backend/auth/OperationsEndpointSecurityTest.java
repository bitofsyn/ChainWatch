package com.chainwatch.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.chainwatch.backend.security.JwtTokenProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** 공개 환경(JWT 켜짐)에서 서버 지표와 API 문서는 관리자만, Prometheus 지표는 수집 토큰으로도 볼 수 있다. */
@SpringBootTest(properties = {
        "chainwatch.security.jwt-enabled=true",
        "chainwatch.security.jwt-secret=test-secret-key-for-operations-endpoint-tests-0123456789",
        "chainwatch.security.metrics-scrape-token=test-scrape-token",
        "chainwatch.demo.login-enabled=true",
        "chainwatch.infra.kafka-enabled=false"
})
@AutoConfigureMockMvc
@AutoConfigureObservability
class OperationsEndpointSecurityTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JwtTokenProvider jwtTokenProvider;

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/prometheus", "/actuator/metrics", "/actuator/info", "/v3/api-docs",
            "/v3/api-docs.yaml", "/v3/api-docs/swagger-config", "/swagger-ui/index.html"})
    void onlyAdminCanOpenOperationsPaths(String path) throws Exception {
        assertThat(statusOf(path, null)).isEqualTo(401);
        assertThat(statusOf(path, demoToken())).isEqualTo(403);
        assertThat(statusOf(path, jwtTokenProvider.createToken("admin", List.of("ROLE_ADMIN")))).isEqualTo(200);
    }

    @Test
    void scrapeTokenOpensOnlyPrometheusMetrics() throws Exception {
        assertThat(statusOf("/actuator/prometheus", "test-scrape-token")).isEqualTo(200);
        assertThat(statusOf("/actuator/prometheus", "wrong-token")).isEqualTo(401);
        assertThat(statusOf("/actuator/metrics", "test-scrape-token")).isEqualTo(401);
        assertThat(statusOf("/api/users", "test-scrape-token")).isEqualTo(401);
    }

    @Test
    void healthStaysPublic() throws Exception {
        assertThat(statusOf("/actuator/health", null)).isNotIn(401, 403);
        assertThat(statusOf("/api/health", null)).isEqualTo(200);
    }

    private int statusOf(String path, String token) throws Exception {
        var request = get(path);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(request).andReturn().getResponse().getStatus();
    }

    private String demoToken() throws Exception {
        String body = mockMvc.perform(post("/api/auth/demo").contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"ANALYST\"}")).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("accessToken").asText();
    }
}
