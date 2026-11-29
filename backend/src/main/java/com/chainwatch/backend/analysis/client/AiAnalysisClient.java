package com.chainwatch.backend.analysis.client;

public interface AiAnalysisClient {
    AiAnalysisResult analyze(AiAnalysisRequest request);

    /**
     * AI 서버가 지금 요청을 받을 수 있는지. 자동 분석 워커가 분석을 보내기 전에 확인한다.
     * 무료 호스팅의 AI 서버는 요청이 없으면 잠드는데, 잠든 서버로 보낸 분석 요청은 즉시 실패해
     * 이벤트만 "분석 실패"로 남았다. 응답이 없으면 워커는 그 주기를 건너뛴다.
     */
    default boolean isReachable() {
        return true;
    }
}
