package com.chainwatch.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * OWASP A01(접근 제어) 회귀 테스트. 개별 경로가 아니라 등록된 API 전부를 훑는다.
 * 새 API를 추가하면서 권한 설정을 빠뜨리면 여기서 실패한다.
 * 일부러 공개하거나 조회자에게 허용하는 API라면 아래 목록에 이유와 함께 추가한다.
 */
@SpringBootTest(properties = {
        "chainwatch.security.jwt-enabled=true",
        "chainwatch.security.jwt-secret=test-secret-key-for-endpoint-policy-tests-0123456789"
})
@AutoConfigureMockMvc
class EndpointAccessPolicyTest {

    /** 로그인 전에 불러야 하는 API. */
    private static final Set<String> PUBLIC = Set.of(
            "GET /api/health",
            "POST /api/auth/login",
            "POST /api/auth/demo",
            "POST /api/auth/refresh",
            "POST /api/auth/password-reset-requests");

    /** 조회자도 쓸 수 있는 변경 API. 자기 계정에만 영향을 준다. */
    private static final Set<String> VIEWER_WRITES = Set.of(
            "POST /api/auth/logout",
            "PATCH /api/auth/password");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Test
    void anonymousIsRejectedByEveryNonPublicEndpoint() throws Exception {
        List<String> open = new ArrayList<>();
        for (String endpoint : endpoints()) {
            if (!PUBLIC.contains(endpoint) && call(endpoint, null) != 401) {
                open.add(endpoint);
            }
        }
        assertThat(open).as("로그인 없이 호출할 수 있는 API").isEmpty();
    }

    @Test
    void viewerCannotChangeAnything() throws Exception {
        List<String> open = new ArrayList<>();
        for (String endpoint : endpoints()) {
            if (!endpoint.startsWith("GET ") && !PUBLIC.contains(endpoint) && !VIEWER_WRITES.contains(endpoint)
                    && call(endpoint, "VIEWER") != 403) {
                open.add(endpoint);
            }
        }
        assertThat(open).as("조회자가 호출할 수 있는 변경 API").isEmpty();
    }

    @Test
    void exceptionsStillExist() {
        // 지워진 API가 예외 목록에 남아 나중에 같은 경로를 무심코 공개하는 것을 막는다.
        assertThat(endpoints()).containsAll(PUBLIC).containsAll(VIEWER_WRITES);
    }

    private List<String> endpoints() {
        List<String> endpoints = handlerMapping.getHandlerMethods().entrySet().stream()
                .filter(entry -> entry.getValue().getBeanType().getName().startsWith("com.chainwatch."))
                .flatMap(entry -> entry.getKey().getPatternValues().stream().flatMap(path -> {
                    Set<RequestMethod> methods = entry.getKey().getMethodsCondition().getMethods();
                    return (methods.isEmpty() ? Set.of(RequestMethod.values()) : methods).stream()
                            .map(method -> method.name() + " " + path);
                }))
                .sorted()
                .toList();
        assertThat(endpoints).hasSizeGreaterThan(20);
        return endpoints;
    }

    private int call(String endpoint, String role) throws Exception {
        String[] parts = endpoint.split(" ", 2);
        MockHttpServletRequestBuilder builder = request(
                HttpMethod.valueOf(parts[0]), parts[1].replaceAll("\\{[^}]+}", "1"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}");
        if (role != null) {
            builder.with(user("access-policy-test").roles(role));
        }
        return mockMvc.perform(builder).andReturn().getResponse().getStatus();
    }
}
