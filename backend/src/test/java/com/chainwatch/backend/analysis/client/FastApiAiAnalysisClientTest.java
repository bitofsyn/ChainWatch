package com.chainwatch.backend.analysis.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.chainwatch.backend.analysis.config.AiAnalysisProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

class FastApiAiAnalysisClientTest {

    private static final String RESPONSE_BODY = """
            {"report":"리포트","rawResponse":"{}","provider":"gemini","model":"gemini-flash","structured":false}
            """;

    @Test
    void sendsSharedTokenHeaderWhenConfigured() {
        AtomicReference<ClientRequest> captured = new AtomicReference<>();

        analyzeWith("shared-token", captured);

        assertThat(captured.get().headers().getFirst(FastApiAiAnalysisClient.TOKEN_HEADER))
                .isEqualTo("shared-token");
    }

    @Test
    void omitsTokenHeaderWhenNotConfigured() {
        AtomicReference<ClientRequest> captured = new AtomicReference<>();

        analyzeWith("", captured);

        assertThat(captured.get().headers().containsKey(FastApiAiAnalysisClient.TOKEN_HEADER)).isFalse();
    }

    @Test
    void reportsReachableOnlyWhenHealthCheckSucceeds() {
        assertThat(clientRespondingToHealthWith(HttpStatus.OK).isReachable()).isTrue();
        assertThat(clientRespondingToHealthWith(HttpStatus.BAD_GATEWAY).isReachable()).isFalse();
    }

    /** 막 기동한 JVM의 첫 요청처럼 응답이 늦어도 제한 시간 안이면 도달 가능으로 본다. */
    @Test
    void toleratesSlowHealthResponseWithinTimeout() {
        FastApiAiAnalysisClient client = clientRespondingToHealthAfter(Duration.ofMillis(200), Duration.ofSeconds(2));

        assertThat(client.isReachable()).isTrue();
    }

    @Test
    void reportsUnreachableWhenHealthResponseExceedsTimeout() {
        FastApiAiAnalysisClient client = clientRespondingToHealthAfter(Duration.ofSeconds(2), Duration.ofMillis(200));

        assertThat(client.isReachable()).isFalse();
    }

    /** 운영에서 기동 직후 첫 확인은 5초를 넘겼다(요청이 3.5초 뒤 AI 서버에 도착). */
    @Test
    void defaultHealthTimeoutCoversColdStartLatency() {
        assertThat(FastApiAiAnalysisClient.HEALTH_TIMEOUT).isGreaterThan(Duration.ofSeconds(10));
    }

    private FastApiAiAnalysisClient clientRespondingToHealthWith(HttpStatus status) {
        WebClient.Builder builder = WebClient.builder().exchangeFunction(request ->
                Mono.just(healthResponse(status)));
        return new FastApiAiAnalysisClient(builder, properties(), new ObjectMapper());
    }

    private FastApiAiAnalysisClient clientRespondingToHealthAfter(Duration delay, Duration healthTimeout) {
        WebClient.Builder builder = WebClient.builder().exchangeFunction(request ->
                Mono.just(healthResponse(HttpStatus.OK)).delayElement(delay));
        return new FastApiAiAnalysisClient(builder, properties(), new ObjectMapper(), healthTimeout);
    }

    private static ClientResponse healthResponse(HttpStatus status) {
        return ClientResponse.create(status)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .body("{\"status\":\"UP\"}")
                .build();
    }

    private static AiAnalysisProperties properties() {
        return new AiAnalysisProperties(
                true, "", "", "http://ai.invalid", "/api/v1/analyze",
                new AiAnalysisProperties.Worker(false, 30_000, 3, 10), "");
    }

    private void analyzeWith(String token, AtomicReference<ClientRequest> captured) {
        WebClient.Builder builder = WebClient.builder().exchangeFunction(request -> {
            captured.set(request);
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body(RESPONSE_BODY)
                    .build());
        });
        AiAnalysisProperties properties = new AiAnalysisProperties(
                true, "", "", "http://ai.invalid", "/api/v1/analyze",
                new AiAnalysisProperties.Worker(false, 30_000, 3, 10), token);

        AiAnalysisResult result = new FastApiAiAnalysisClient(builder, properties, new ObjectMapper())
                .analyze(new AiAnalysisRequest(1L, null, null, "LARGE_TRANSFER", "HIGH", 85,
                        "0xabc", "0xdef", "대규모 이체"));

        assertThat(result.report()).isEqualTo("리포트");
    }
}
