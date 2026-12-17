package com.chainwatch.backend.common.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * OWASP A10(예외 처리) 회귀 테스트. 본문을 받는 API 전부에 읽을 수 없는 입력을 보낸다.
 * 클라이언트 잘못을 500으로 답하면 서버 장애와 구분되지 않고, 요청마다 스택 트레이스가 쌓인다(ZAP이 발견).
 */
@SpringBootTest(properties = {
        "chainwatch.security.jwt-enabled=true",
        "chainwatch.security.jwt-secret=test-secret-key-for-invalid-input-tests-0123456789"
})
@AutoConfigureMockMvc
class InvalidInputTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Test
    void malformedJsonIsBadRequest() throws Exception {
        assertEveryBodyEndpointReturns(400, "{\"a\":", MediaType.APPLICATION_JSON);
    }

    @Test
    void wrongJsonTypeIsBadRequest() throws Exception {
        assertEveryBodyEndpointReturns(400, "[1]", MediaType.APPLICATION_JSON);
    }

    @Test
    void unsupportedContentTypeIsRejected() throws Exception {
        assertEveryBodyEndpointReturns(415, "a=1", MediaType.APPLICATION_FORM_URLENCODED);
    }

    private void assertEveryBodyEndpointReturns(int expected, String body, MediaType contentType) throws Exception {
        List<String> endpoints = bodyEndpoints();
        assertThat(endpoints).hasSizeGreaterThan(8);
        List<String> wrong = new ArrayList<>();
        for (String endpoint : endpoints) {
            String[] parts = endpoint.split(" ", 2);
            int status = mockMvc.perform(request(HttpMethod.valueOf(parts[0]), parts[1].replaceAll("\\{[^}]+}", "1"))
                            .with(user("invalid-input-test").roles("ADMIN"))
                            .contentType(contentType)
                            .content(body))
                    .andReturn().getResponse().getStatus();
            if (status != expected) {
                wrong.add(endpoint + " → " + status);
            }
        }
        assertThat(wrong).isEmpty();
    }

    private List<String> bodyEndpoints() {
        return handlerMapping.getHandlerMethods().entrySet().stream()
                .filter(entry -> entry.getValue().getBeanType().getName().startsWith("com.chainwatch."))
                .filter(entry -> Arrays.stream(entry.getValue().getMethodParameters())
                        .anyMatch(parameter -> parameter.hasParameterAnnotation(RequestBody.class)))
                .flatMap(entry -> entry.getKey().getMethodsCondition().getMethods().stream()
                        .flatMap(method -> entry.getKey().getPatternValues().stream().map(path -> method + " " + path)))
                .sorted()
                .toList();
    }
}
