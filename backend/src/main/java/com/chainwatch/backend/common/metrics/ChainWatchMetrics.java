package com.chainwatch.backend.common.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * ChainWatch 도메인 지표. /actuator/prometheus로 노출되어
 * 탐지량, 알림 성공/실패, AI 분석 결과를 Prometheus에서 추적할 수 있다.
 */
@Component
public class ChainWatchMetrics {

    private final MeterRegistry meterRegistry;

    public ChainWatchMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void recordDetectionEvent(String eventType, String riskLevel) {
        Counter.builder("chainwatch.detection.events")
                .description("Detection events persisted")
                .tag("event_type", safe(eventType))
                .tag("risk_level", safe(riskLevel))
                .register(meterRegistry)
                .increment();
    }

    /** 새 이벤트 대신 같은 사안의 열린 이벤트에 합친 재탐지 수. */
    public void recordRedetection(String eventType) {
        Counter.builder("chainwatch.detection.redetections")
                .description("Re-detections merged into an open event of the same wallet and rule")
                .tag("event_type", safe(eventType))
                .register(meterRegistry)
                .increment();
    }

    public void recordNotification(String channel, boolean success) {
        Counter.builder("chainwatch.notifications.sent")
                .description("Notification delivery attempts")
                .tag("channel", safe(channel))
                .tag("result", success ? "success" : "failure")
                .register(meterRegistry)
                .increment();
    }

    public void recordAiAnalysis(String status) {
        Counter.builder("chainwatch.ai.analysis")
                .description("AI analysis reports by resulting status")
                .tag("status", safe(status))
                .register(meterRegistry)
                .increment();
    }

    /** 횟수 제한으로 거절한 로그인 요청 수. scope는 account_ip, ip 또는 demo_ip. */
    public void recordLoginRateLimited(String scope) {
        Counter.builder("chainwatch.auth.login.rate.limited")
                .description("Login requests rejected by the attempt limit")
                .tag("scope", safe(scope))
                .register(meterRegistry)
                .increment();
    }

    private String safe(String value) {
        return value != null ? value : "unknown";
    }
}
