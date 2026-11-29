package com.chainwatch.backend.analysis.client;

import com.chainwatch.backend.analysis.config.AiAnalysisProperties;
import com.chainwatch.backend.analysis.exception.AiAnalysisException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

@Component
@ConditionalOnProperty(prefix = "chainwatch.ai", name = "enabled", havingValue = "true")
public class FastApiAiAnalysisClient implements AiAnalysisClient {

    private static final Logger log = LoggerFactory.getLogger(FastApiAiAnalysisClient.class);

    /** AI 서버의 프로바이더 폴백(최악 ~90s: claude 45s → gemini 45s)을 수용한다. 호출은 @Async 경로. */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(120);

    static final String TOKEN_HEADER = "X-ChainWatch-AI-Token";

    /**
     * 상태 확인 제한 시간. 잠든 AI 서버는 호스팅(Render)이 곧바로 429로 답하고, 깨어 있는 서버는 1초 안에 답하므로
     * 이 시간을 다 기다리는 경우는 백엔드가 막 기동했거나 AI 서버가 기동 중일 때뿐이다.
     * 무료 인스턴스에서 막 뜬 JVM의 첫 HTTPS 요청은 5초를 넘겨, 기동 직후 첫 확인이 매번 실패하고 자동 분석이
     * 한 주기(3분) 늦어졌다(2026-11-29 운영에서 두 번 재현: 요청이 3.5초 뒤 AI 서버에 도착). 스케줄러 스레드
     * 3개 중 하나를 붙잡는 시간이므로 그 지연을 넉넉히 덮을 만큼만 둔다.
     */
    static final Duration HEALTH_TIMEOUT = Duration.ofSeconds(15);
    private static final String HEALTH_PATH = "/health";

    private final WebClient webClient;
    private final AiAnalysisProperties properties;
    private final ObjectMapper objectMapper;
    private final Duration healthTimeout;

    @Autowired
    public FastApiAiAnalysisClient(
            WebClient.Builder webClientBuilder,
            AiAnalysisProperties properties,
            ObjectMapper objectMapper
    ) {
        this(webClientBuilder, properties, objectMapper, HEALTH_TIMEOUT);
    }

    FastApiAiAnalysisClient(
            WebClient.Builder webClientBuilder,
            AiAnalysisProperties properties,
            ObjectMapper objectMapper,
            Duration healthTimeout
    ) {
        WebClient.Builder builder = webClientBuilder.baseUrl(properties.baseUrl());
        if (properties.apiToken() != null && !properties.apiToken().isBlank()) {
            builder = builder.defaultHeader(TOKEN_HEADER, properties.apiToken());
        }
        this.webClient = builder.build();
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.healthTimeout = healthTimeout;
    }

    @Override
    public AiAnalysisResult analyze(AiAnalysisRequest request) {
        FastApiAiAnalysisResponse response;
        try {
            response = webClient.post()
                    .uri(properties.analyzePath())
                    .bodyValue(request)
                    .retrieve()
                    .bodyToMono(FastApiAiAnalysisResponse.class)
                    .timeout(REQUEST_TIMEOUT)
                    .block();
        } catch (AiAnalysisException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new AiAnalysisException("AI analysis request failed or timed out", exception);
        }

        if (response == null || response.report() == null || response.report().isBlank()) {
            throw new AiAnalysisException("AI analysis server returned an empty report");
        }

        return new AiAnalysisResult(
                response.report(),
                response.rawResponse(),
                toStructuredJson(response),
                response.provider(),
                response.model()
        );
    }

    @Override
    public boolean isReachable() {
        try {
            webClient.get()
                    .uri(HEALTH_PATH)
                    .retrieve()
                    .toBodilessEntity()
                    .block(healthTimeout);
            return true;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    /** 구조화 필드를 JSON 문자열로 직렬화한다. 비구조화 응답이거나 직렬화 실패 시 null. */
    private String toStructuredJson(FastApiAiAnalysisResponse response) {
        if (!Boolean.TRUE.equals(response.structured())) {
            return null;
        }
        AiStructuredAnalysis structured = new AiStructuredAnalysis(
                response.riskSummary(),
                response.evidence(),
                response.possibleScenarios(),
                response.recommendedActions(),
                response.confidence(),
                response.falsePositiveFactors(),
                response.escalationLevel()
        );
        try {
            return objectMapper.writeValueAsString(structured);
        } catch (JsonProcessingException exception) {
            log.warn("Failed to serialize structured AI analysis; keeping text-only report", exception);
            return null;
        }
    }

    private record FastApiAiAnalysisResponse(
            String report,
            String rawResponse,
            String provider,
            String model,
            Boolean structured,
            String riskSummary,
            List<AiStructuredAnalysis.EvidenceItem> evidence,
            List<String> possibleScenarios,
            List<String> recommendedActions,
            String confidence,
            List<String> falsePositiveFactors,
            String escalationLevel
    ) {
    }
}
