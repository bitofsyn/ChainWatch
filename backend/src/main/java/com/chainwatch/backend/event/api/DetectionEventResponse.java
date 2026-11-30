package com.chainwatch.backend.event.api;

import com.chainwatch.backend.event.domain.DetectionEvent;
import com.chainwatch.backend.event.domain.EventStatus;
import com.chainwatch.backend.event.domain.EventType;
import com.chainwatch.backend.event.domain.RiskLevel;
import java.time.Instant;

public record DetectionEventResponse(
        Long id,
        EventType eventType,
        RiskLevel riskLevel,
        Integer riskScore,
        String summary,
        String walletAddress,
        String txHash,
        String network,
        Instant detectedAt,
        EventStatus status,
        String assignee,
        Instant statusChangedAt,
        String resolutionReason,
        String falsePositiveReason,
        String notes,
        /** 같은 지갑·규칙이 이 이벤트가 열려 있는 동안 다시 탐지한 횟수(합친 중복 포함) */
        int redetectionCount,
        /** 같은 사안이 마지막으로 탐지된 시각 (재탐지가 없으면 detectedAt) */
        Instant lastDetectedAt
) {
    public static DetectionEventResponse from(DetectionEvent event) {
        return new DetectionEventResponse(
                event.getId(),
                event.getEventType(),
                event.getRiskLevel(),
                event.getRiskScore(),
                event.getSummary(),
                event.getWalletAddress(),
                event.getTransaction() != null ? event.getTransaction().getTxHash() : null,
                event.getNetwork(),
                event.getDetectedAt(),
                event.getStatus(),
                event.getAssignee(),
                event.getStatusChangedAt(),
                event.getResolutionReason(),
                event.getFalsePositiveReason(),
                event.getNotes(),
                event.getRedetectionCount(),
                event.getLastDetectedAt()
        );
    }
}
