package com.chainwatch.backend.analysis.service;

import com.chainwatch.backend.analysis.client.AiStructuredAnalysis;
import com.chainwatch.backend.event.domain.DetectionEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;

/**
 * 둘러보기 세션용 예시 AI 분석. 실제 AI 모델을 부르지 않고 이벤트의 탐지 근거로 만든다.
 * 방문자가 AI 분석 화면 흐름을 볼 수 있게 하되, 외부 API 비용과 남용을 막는다.
 */
final class DemoAiAnalysisSample {

    static final String PROVIDER = "demo";
    static final String MODEL = "sample";

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private DemoAiAnalysisSample() {
    }

    static String report(DetectionEvent event) {
        return "[둘러보기 예시 분석] 실제 AI 모델을 호출하지 않고 탐지 근거로 만든 예시입니다.\n"
                + "지갑 " + event.getWalletAddress() + "에서 " + event.getEventType() + " 패턴이 탐지되었습니다"
                + " (위험도 " + event.getRiskLevel() + ", 점수 " + event.getRiskScore() + ").\n"
                + "탐지 요약: " + event.getSummary();
    }

    static String structuredJson(DetectionEvent event) {
        List<AiStructuredAnalysis.EvidenceItem> evidence = new ArrayList<>();
        evidence.add(new AiStructuredAnalysis.EvidenceItem("detection_rule", event.getSummary()));
        evidence.add(new AiStructuredAnalysis.EvidenceItem("risk_score",
                "룰 엔진 위험 점수 " + event.getRiskScore() + " (" + event.getRiskLevel() + ")"));
        String level = String.valueOf(event.getRiskLevel());
        AiStructuredAnalysis analysis = new AiStructuredAnalysis(
                "[예시] " + event.getEventType() + " 패턴으로 탐지된 지갑입니다. 실제 분석에서는 AI가 거래 흐름과 "
                        + "제재 목록을 함께 검토해 이 자리에 위험 요약을 적습니다.",
                evidence,
                List.of("자금 세탁을 위한 분산·집중 송금", "거래소·브리지 이용에 따른 정상 패턴"),
                List.of("연결된 거래와 상대 지갑을 확인합니다", "필요하면 담당자를 지정하고 처리 상태를 바꿉니다"),
                "low",
                List.of("둘러보기 예시라 실제 근거를 검토하지 않았습니다"),
                "HIGH".equals(level) || "CRITICAL".equals(level) ? "escalate" : "monitor");
        try {
            return OBJECT_MAPPER.writeValueAsString(analysis);
        } catch (JsonProcessingException failure) {
            return null;
        }
    }
}
