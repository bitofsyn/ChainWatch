package com.chainwatch.backend.analysis.service;

import com.chainwatch.backend.analysis.client.AiAnalysisClient;
import com.chainwatch.backend.analysis.client.AiAnalysisRequest;
import com.chainwatch.backend.analysis.client.AiAnalysisResult;
import com.chainwatch.backend.analysis.config.AiAnalysisProperties;
import com.chainwatch.backend.analysis.domain.AiAnalysisReport;
import com.chainwatch.backend.analysis.domain.AnalysisStatus;
import com.chainwatch.backend.analysis.repository.AiAnalysisReportRepository;
import com.chainwatch.backend.auth.demo.DemoDataContext;
import com.chainwatch.backend.common.exception.ConflictException;
import com.chainwatch.backend.common.exception.ResourceNotFoundException;
import com.chainwatch.backend.common.metrics.ChainWatchMetrics;
import com.chainwatch.backend.event.domain.DetectionEvent;
import com.chainwatch.backend.event.repository.DetectionEventRepository;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AiAnalysisService {

    private final AiAnalysisClient aiAnalysisClient;
    private final AiAnalysisReportRepository aiAnalysisReportRepository;
    private final DetectionEventRepository detectionEventRepository;
    private final AiAnalysisProperties properties;
    private final ChainWatchMetrics metrics;
    private final TransactionTemplate transactions;

    private static final long DEFAULT_STALE_PENDING_MINUTES = 10;

    public AiAnalysisService(
            AiAnalysisClient aiAnalysisClient,
            AiAnalysisReportRepository aiAnalysisReportRepository,
            DetectionEventRepository detectionEventRepository,
            AiAnalysisProperties properties,
            ChainWatchMetrics metrics,
            PlatformTransactionManager transactionManager
    ) {
        this.transactions = new TransactionTemplate(transactionManager);
        this.aiAnalysisClient = aiAnalysisClient;
        this.aiAnalysisReportRepository = aiAnalysisReportRepository;
        this.detectionEventRepository = detectionEventRepository;
        this.properties = properties;
        this.metrics = metrics;
    }

    /**
     * 사용자가 요청한 동기 분석. 같은 이벤트의 분석이 이미 진행 중이면 다시 시작하지 않는다.
     */
    public AiAnalysisReport analyzeOnRequest(Long eventId) {
        if (!DemoDataContext.isActive()) {
            transactions.executeWithoutResult(status -> rejectIfInFlight(eventId));
        }
        return analyzeEvent(eventId);
    }

    /**
     * 사용자가 요청한 비동기 분석 접수. 진행 중인 분석이 있으면 409로 거절해 같은 이벤트로
     * 외부 AI를 반복 호출하지 못하게 한다.
     */
    @Transactional
    public AiAnalysisReport requestAnalysis(Long eventId) {
        rejectIfInFlight(eventId);
        return markPending(eventId);
    }

    /**
     * 외부 AI 호출(최대 2분)은 트랜잭션 밖에서 한다. 호출하는 동안 DB 연결을 붙잡으면
     * 동시 요청 몇 개로 연결 풀이 바닥난다.
     */
    public AiAnalysisReport analyzeEvent(Long eventId) {
        if (DemoDataContext.isActive()) {
            // 둘러보기 세션은 외부 AI를 부르지 않는다. 결과는 체험 데이터에만 저장된다.
            return transactions.execute(status -> {
                DetectionEvent event = requireEvent(eventId);
                return upsertReport(event, AnalysisStatus.COMPLETED, DemoAiAnalysisSample.report(event), null,
                        DemoAiAnalysisSample.structuredJson(event), DemoAiAnalysisSample.PROVIDER,
                        DemoAiAnalysisSample.MODEL);
            });
        }

        AiAnalysisRequest request = transactions.execute(status -> toRequest(requireEvent(eventId)));

        long startedNanos = System.nanoTime();
        AiAnalysisResult result = aiAnalysisClient.analyze(request);
        long processingMs = Math.max(1, (System.nanoTime() - startedNanos) / 1_000_000);

        return transactions.execute(status -> {
            // provider/model은 AI 서버가 실제 사용한 값을 우선 기록한다(폴백 발생 시에도 정확).
            AiAnalysisReport report = upsertReport(
                    requireEvent(eventId),
                    AnalysisStatus.COMPLETED,
                    result.report(),
                    result.rawResponse(),
                    result.structuredJson(),
                    orDefault(result.provider(), properties.provider()),
                    orDefault(result.model(), properties.model())
            );
            report.recordProcessingMs(processingMs);
            return report;
        });
    }

    private DetectionEvent requireEvent(Long eventId) {
        return detectionEventRepository.findById(eventId)
                .orElseThrow(() -> new ResourceNotFoundException("Detection event not found: " + eventId));
    }

    /** 멈춘 PENDING은 워커가 다시 제출하는 기준(stale-pending-minutes)이 지나면 진행 중으로 보지 않는다. */
    private void rejectIfInFlight(Long eventId) {
        long staleMinutes = properties.worker() != null && properties.worker().stalePendingMinutes() > 0
                ? properties.worker().stalePendingMinutes()
                : DEFAULT_STALE_PENDING_MINUTES;
        Instant freshSince = Instant.now().minus(Duration.ofMinutes(staleMinutes));
        aiAnalysisReportRepository.findByDetectionEventId(eventId)
                .filter(report -> report.getStatus() == AnalysisStatus.PENDING
                        && report.getAnalyzedAt() != null && report.getAnalyzedAt().isAfter(freshSince))
                .ifPresent(report -> {
                    throw new ConflictException("이 이벤트의 AI 분석이 이미 진행 중입니다.");
                });
    }

    /** 비동기 분석 요청 접수 시 PENDING 리포트를 먼저 기록해 진행 상태를 조회 가능하게 한다. */
    @Transactional
    public AiAnalysisReport markPending(Long eventId) {
        DetectionEvent event = detectionEventRepository.findById(eventId)
                .orElseThrow(() -> new ResourceNotFoundException("Detection event not found: " + eventId));

        AiAnalysisReport report = upsertReport(event, AnalysisStatus.PENDING, "AI 분석이 진행 중입니다.", null, null,
                properties.provider(), properties.model());
        report.recordProcessingMs(null);
        return report;
    }

    @Transactional
    public AiAnalysisReport markFailed(Long eventId, String reason) {
        DetectionEvent event = detectionEventRepository.findById(eventId)
                .orElseThrow(() -> new ResourceNotFoundException("Detection event not found: " + eventId));

        String message = "AI 분석 실패: " + (reason != null ? reason : "unknown error");
        AiAnalysisReport report = upsertReport(event, AnalysisStatus.FAILED, truncate(message, 2000), null, null,
                properties.provider(), properties.model());
        report.recordProcessingMs(null);
        return report;
    }

    private AiAnalysisReport upsertReport(
            DetectionEvent event,
            AnalysisStatus status,
            String report,
            String rawResponse,
            String structuredReport,
            String provider,
            String model
    ) {
        // 컬럼 한도 초과 시 잘린 JSON을 저장하는 대신 텍스트 리포트만 유지한다.
        String storedStructuredReport =
                (structuredReport != null && structuredReport.length() > 8000) ? null : structuredReport;
        // LLM 응답 길이는 통제 밖이므로 텍스트 필드는 컬럼 한도로 잘라 저장 실패를 막는다.
        String storedPromptSummary = truncate(event.getSummary(), 1000);
        String storedReport = report != null ? truncate(report, 2000) : null;
        String storedRawResponse = rawResponse != null ? truncate(rawResponse, 4000) : null;
        if (!DemoDataContext.isActive()) {
            metrics.recordAiAnalysis(status.name());
        }
        Instant analyzedAt = Instant.now();
        return aiAnalysisReportRepository.findByDetectionEventId(event.getId())
                .map(existing -> {
                    existing.update(
                            status,
                            provider,
                            model,
                            storedPromptSummary,
                            storedReport,
                            storedRawResponse,
                            storedStructuredReport,
                            analyzedAt
                    );
                    return aiAnalysisReportRepository.save(existing);
                })
                .orElseGet(() -> aiAnalysisReportRepository.save(new AiAnalysisReport(
                        event,
                        status,
                        provider,
                        model,
                        storedPromptSummary,
                        storedReport,
                        storedRawResponse,
                        storedStructuredReport,
                        analyzedAt
                )));
    }

    private static String orDefault(String value, String fallback) {
        return value != null && !value.isBlank() ? value : fallback;
    }

    private String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    @Transactional(readOnly = true)
    public AiAnalysisReport getReport(Long eventId) {
        return aiAnalysisReportRepository.findByDetectionEventId(eventId).orElse(null);
    }

    private AiAnalysisRequest toRequest(DetectionEvent event) {
        return new AiAnalysisRequest(
                event.getId(),
                properties.provider(),
                properties.model(),
                event.getEventType().name(),
                event.getRiskLevel().name(),
                event.getRiskScore(),
                event.getWalletAddress(),
                event.getTransaction() != null ? event.getTransaction().getTxHash() : null,
                event.getSummary()
        );
    }
}
