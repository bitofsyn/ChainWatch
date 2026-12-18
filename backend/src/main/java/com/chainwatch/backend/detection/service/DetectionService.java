package com.chainwatch.backend.detection.service;

import com.chainwatch.backend.casework.domain.EventActivity;
import com.chainwatch.backend.casework.repository.EventActivityRepository;
import com.chainwatch.backend.common.metrics.ChainWatchMetrics;
import com.chainwatch.backend.detection.config.DetectionThresholdsProvider;
import com.chainwatch.backend.detection.domain.DetectionCommand;
import com.chainwatch.backend.detection.domain.DetectionEventCreated;
import com.chainwatch.backend.detection.rule.DetectionRule;
import com.chainwatch.backend.event.domain.DetectionEvent;
import com.chainwatch.backend.event.domain.EventType;
import com.chainwatch.backend.event.domain.RiskLevel;
import com.chainwatch.backend.event.repository.DetectionEventRepository;
import com.chainwatch.backend.messaging.producer.ChainWatchKafkaProducer;
import com.chainwatch.backend.messaging.producer.DetectedEventMessage;
import com.chainwatch.backend.transaction.domain.Transaction;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 중복 저장 방지는 2중으로 동작한다.
 * 1) 애플리케이션 레벨 exists 체크: 일반 경로에서 중복 저장을 걸러낸다.
 * 2) detection_events (transaction_id, event_type) DB 유니크 제약: 동시 처리/멀티 인스턴스/
 *    Kafka 재소비 경합에서 exists 체크를 동시에 통과해도 한쪽 커밋만 성공한다.
 *    실패한 쪽은 트랜잭션 롤백 후 재처리 시 exists 체크로 수렴하므로 중복 이벤트가 남지 않는다.
 *    (KAFKA 모드에서는 DefaultErrorHandler의 재시도가 재처리를 담당한다.)
 */
@Service
public class DetectionService {

    private static final Logger log = LoggerFactory.getLogger(DetectionService.class);

    private final List<DetectionRule> detectionRules;
    private final DetectionThresholdsProvider thresholds;
    private final DetectionEventRepository detectionEventRepository;
    private final ChainWatchKafkaProducer kafkaProducer;
    private final ChainWatchMetrics metrics;
    private final ObjectMapper objectMapper;
    private com.chainwatch.backend.casework.service.ExcludedAddressRegistry excludedAddressRegistry;
    private org.springframework.context.ApplicationEventPublisher eventPublisher;
    private EventActivityRepository eventActivityRepository;

    public DetectionService(
            List<DetectionRule> detectionRules,
            DetectionThresholdsProvider thresholds,
            DetectionEventRepository detectionEventRepository,
            ChainWatchKafkaProducer kafkaProducer,
            ChainWatchMetrics metrics,
            ObjectMapper objectMapper
    ) {
        this.detectionRules = detectionRules;
        this.thresholds = thresholds;
        this.detectionEventRepository = detectionEventRepository;
        this.kafkaProducer = kafkaProducer;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
    }

    /** 관리자가 승인한 탐지 예외 주소. 테스트 등 레지스트리가 없는 구성에서는 예외 없이 동작한다. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setExcludedAddressRegistry(
            com.chainwatch.backend.casework.service.ExcludedAddressRegistry excludedAddressRegistry) {
        this.excludedAddressRegistry = excludedAddressRegistry;
    }

    /** 재탐지를 이벤트 처리 이력에 남긴다. 테스트 등 저장소가 없는 구성에서는 횟수만 센다. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setEventActivityRepository(EventActivityRepository eventActivityRepository) {
        this.eventActivityRepository = eventActivityRepository;
    }

    /** 탐지 이벤트 저장을 프로세스 안의 후속 처리(단독 실행 구성의 알림)에 알린다. 테스트 구성에서는 없을 수 있다. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setEventPublisher(org.springframework.context.ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    /** 제재 주소 탐지는 예외 주소로도 끌 수 없다. */
    private boolean isExcluded(com.chainwatch.backend.detection.domain.DetectionCommand command) {
        return excludedAddressRegistry != null
                && command.eventType() != EventType.SANCTIONED_ADDRESS
                && excludedAddressRegistry.isExcluded(command.walletAddress());
    }

    @Transactional
    public void analyzeTransactions(List<Transaction> transactions) {
        for (Transaction transaction : transactions) {
            analyzeTransaction(transaction);
        }
    }

    @Transactional
    public void analyzeTransaction(Transaction transaction) {
        for (DetectionRule detectionRule : detectionRules) {
            // cooldown 안에 같은 지갑·같은 유형 이벤트가 이미 있으면 룰 평가 자체를 건너뛴다.
            // 발화 폭증 방지가 목적이고, 부수적으로 룰의 창 집계 쿼리도 절감된다(catch-up 성능).
            if (isInCooldown(detectionRule, transaction)) {
                continue;
            }
            detectionRule.evaluate(transaction)
                    .filter(command -> !isExcluded(command))
                    .filter(command -> !detectionEventRepository.existsByTransactionIdAndEventType(
                            command.transaction().getId(),
                            command.eventType()
                    ))
                    .ifPresent(this::recordDetection);
        }
    }

    /**
     * 같은 지갑·같은 규칙의 종결 전 이벤트가 있으면 새 이벤트를 만들지 않고 그 이벤트에 재탐지로 합친다.
     * 패턴 규칙은 같은 지갑에서 cooldown이 끝날 때마다 다시 발화해, 실질적으로 같은 사안이 분석가 큐와
     * AI 분석 대기에 여러 건으로 쌓였다(2026-11-30 운영: HIGH 미처리 1,612건 중 약 70%).
     */
    private void recordDetection(DetectionCommand command) {
        DetectionEvent open = findMergeTarget(command);
        if (open != null) {
            mergeRedetection(open, command);
            return;
        }
        DetectionEvent event = detectionEventRepository.save(toDetectionEvent(command));
        metrics.recordDetectionEvent(event.getEventType().name(), event.getRiskLevel().name());
        DetectedEventMessage message = DetectedEventMessage.from(event);
        String key = event.getTransaction() != null
                ? event.getTransaction().getTxHash()
                : String.valueOf(event.getId());
        afterCommit(() -> kafkaProducer.publishDetectedEvent(message, key));
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new DetectionEventCreated(message));
        }
    }

    /**
     * 이벤트 저장이 커밋된 뒤에 실행한다. 블록 처리가 롤백되면 저장되지 않은 이벤트로 알림·피드가
     * 나가고, 재시도 때는 새 ID로 한 번 더 나간다. 트랜잭션 밖에서 불리면 바로 실행한다.
     */
    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    /**
     * 합칠 대표 이벤트: 같은 지갑·같은 유형에서 먼저 탐지된 종결 전 이벤트 중 위험도가 이번 탐지 이상인 것.
     * 더 높은 위험도로 탐지되면 새 이벤트로 올린다. 제재 주소(CRITICAL)는 거래마다 건별로 남긴다.
     */
    private DetectionEvent findMergeTarget(DetectionCommand command) {
        if (command.riskLevel() == RiskLevel.CRITICAL
                || command.eventType() == EventType.SANCTIONED_ADDRESS
                || command.walletAddress() == null) {
            return null;
        }
        List<RiskLevel> sameOrHigher = Arrays.stream(RiskLevel.values())
                .filter(level -> level != RiskLevel.CRITICAL && level.compareTo(command.riskLevel()) >= 0)
                .toList();
        return detectionEventRepository.findOpenByWalletAndTypeOldestFirst(
                        command.walletAddress(), command.eventType(), sameOrHigher, PageRequest.of(0, 1))
                .stream()
                .findFirst()
                .orElse(null);
    }

    private void mergeRedetection(DetectionEvent open, DetectionCommand command) {
        String txHash = command.transaction() != null ? command.transaction().getTxHash() : null;
        if (eventActivityRepository != null && txHash != null
                && eventActivityRepository.existsByEventIdAndTypeAndDetailContaining(
                        open.getId(), EventActivity.TYPE_REDETECTED, txHash)) {
            // 같은 거래를 다시 처리해도(Kafka 재전달, reorg 되감기 재수집) 재탐지는 한 번만 센다.
            return;
        }
        open.recordRedetection(Instant.now());
        detectionEventRepository.save(open);
        metrics.recordRedetection(command.eventType().name());
        if (eventActivityRepository != null) {
            String detail = "같은 규칙이 다시 탐지했습니다: " + command.summary()
                    + (txHash != null ? " (거래 " + txHash + ")" : "");
            eventActivityRepository.save(new EventActivity(
                    open.getId(), EventActivity.SYSTEM_ACTOR, EventActivity.TYPE_REDETECTED, detail));
        }
    }

    /**
     * 룰이 cooldown 대상을 선언했고 그 룰의 대상 지갑에 대해 창 안에 기존 이벤트가 있거나 재탐지가 있었으면 true.
     * detectedAt이 벽시계 기준이므로 cutoff도 현재 시각 기준으로 계산한다 — catch-up으로
     * 과거 블록을 처리 중이어도 실시간 30분당 지갑별 1건으로 발화가 억제된다.
     */
    private boolean isInCooldown(DetectionRule detectionRule, Transaction transaction) {
        EventType cooldownType = detectionRule.cooldownEventType();
        if (cooldownType == null || thresholds.current().ruleCooldownMinutes() <= 0) {
            return false;
        }
        Instant cutoff = Instant.now()
                .minus(thresholds.current().ruleCooldownMinutes(), java.time.temporal.ChronoUnit.MINUTES);
        String wallet = detectionRule.cooldownWalletAddress(transaction);
        if (wallet == null) {
            return false;
        }
        return detectionEventRepository.existsDetectedSince(wallet, cooldownType, cutoff);
    }

    private DetectionEvent toDetectionEvent(DetectionCommand command) {
        DetectionEvent event = new DetectionEvent(
                command.eventType(),
                command.riskLevel(),
                command.riskScore(),
                command.summary(),
                command.walletAddress(),
                Instant.now(),
                command.transaction()
        );
        event.attachRuleEvidence(command.ruleVersion(), serializeEvidence(command));
        return event;
    }

    /**
     * evidence를 {"rule": ..., "ruleVersion": ..., ...룰별 필드} 형태의 JSON으로 직렬화한다.
     * 직렬화 실패는 탐지 자체를 막지 않도록 null(evidence 없음)로 강등한다.
     */
    private String serializeEvidence(DetectionCommand command) {
        if (command.ruleName() == null && (command.evidence() == null || command.evidence().isEmpty())) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("rule", command.ruleName());
        payload.put("ruleVersion", command.ruleVersion());
        if (command.evidence() != null) {
            payload.putAll(command.evidence());
        }
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JacksonException exception) {
            log.warn("Failed to serialize detection evidence for rule {} (eventType={}); storing event without evidence",
                    command.ruleName(), command.eventType(), exception);
            return null;
        }
    }
}
