package com.chainwatch.backend.detection.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chainwatch.backend.casework.domain.EventActivity;
import com.chainwatch.backend.casework.repository.EventActivityRepository;
import com.chainwatch.backend.common.metrics.ChainWatchMetrics;
import com.chainwatch.backend.detection.config.DetectionProperties;
import com.chainwatch.backend.detection.config.DetectionThresholds;
import com.chainwatch.backend.detection.config.DetectionThresholdsProvider;
import com.chainwatch.backend.detection.rule.LargeTransferDetectionRule;
import com.chainwatch.backend.event.domain.DetectionEvent;
import com.chainwatch.backend.event.domain.EventType;
import com.chainwatch.backend.event.domain.RiskLevel;
import com.chainwatch.backend.event.repository.DetectionEventRepository;
import com.chainwatch.backend.messaging.producer.ChainWatchKafkaProducer;
import com.chainwatch.backend.transaction.domain.Transaction;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DetectionServiceTest {

    @Mock
    private DetectionEventRepository detectionEventRepository;

    @Mock
    private ChainWatchKafkaProducer kafkaProducer;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private DetectionService detectionService;

    @BeforeEach
    void setUp() {
        DetectionProperties properties = new DetectionProperties(
                DetectionProperties.DetectionTransport.SYNC,
                new BigDecimal("100.0"), null, 0, 10, 0, 15, 0, List.of(), List.of());
        DetectionThresholdsProvider thresholds = () -> DetectionThresholds.fromProperties(properties);
        detectionService = new DetectionService(
                List.of(new LargeTransferDetectionRule(thresholds)),
                thresholds,
                detectionEventRepository,
                kafkaProducer,
                new ChainWatchMetrics(new SimpleMeterRegistry()),
                objectMapper
        );
    }

    @Test
    void persistsRuleEvidenceJsonOnDetectionEvent() throws Exception {
        when(detectionEventRepository.existsByTransactionIdAndEventType(any(), any())).thenReturn(false);
        when(detectionEventRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        detectionService.analyzeTransaction(transaction(new BigDecimal("250")));

        ArgumentCaptor<DetectionEvent> captor = ArgumentCaptor.forClass(DetectionEvent.class);
        verify(detectionEventRepository).save(captor.capture());
        DetectionEvent event = captor.getValue();
        assertThat(event.getRuleVersion()).isEqualTo("1.0");
        assertThat(event.getEvidence()).isNotBlank();

        JsonNode evidence = objectMapper.readTree(event.getEvidence());
        assertThat(evidence.get("rule").asText()).isEqualTo("large-transfer");
        assertThat(evidence.get("ruleVersion").asText()).isEqualTo("1.0");
        assertThat(evidence.get("thresholdEth").decimalValue()).isEqualByComparingTo(new BigDecimal("100.0"));
        assertThat(evidence.get("observedAmountEth").decimalValue()).isEqualByComparingTo(new BigDecimal("250"));
        verify(kafkaProducer).publishDetectedEvent(any(), anyString());
    }

    /** 재전달·중복 소비 시 exists 체크로 수렴해 이벤트 저장/발행이 반복되지 않는다 (멱등성). */
    @Test
    void duplicateDeliveryDoesNotSaveOrPublishAgain() {
        when(detectionEventRepository.existsByTransactionIdAndEventType(any(), any())).thenReturn(true);

        detectionService.analyzeTransaction(transaction(new BigDecimal("250")));

        verify(detectionEventRepository, never()).save(any());
        verify(kafkaProducer, never()).publishDetectedEvent(any(), anyString());
    }

    @Test
    void belowThresholdTransactionCreatesNoEvent() {
        detectionService.analyzeTransaction(transaction(BigDecimal.ONE));

        verify(detectionEventRepository, never()).existsByTransactionIdAndEventType(any(), any());
        verify(detectionEventRepository, never()).save(any());
    }

    @Test
    void eventTypeMatchesRuleThatFired() {
        when(detectionEventRepository.existsByTransactionIdAndEventType(any(), any())).thenReturn(false);
        when(detectionEventRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        detectionService.analyzeTransaction(transaction(new BigDecimal("250")));

        ArgumentCaptor<DetectionEvent> captor = ArgumentCaptor.forClass(DetectionEvent.class);
        verify(detectionEventRepository).save(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo(EventType.LARGE_TRANSFER);
    }

    /** cooldown 창 안에 같은 지갑·같은 유형 이벤트가 있으면 룰 평가(창 집계 쿼리) 자체를 생략한다. */
    @Test
    void cooldownSkipsPatternRuleEvaluationForRecentlyFlaggedWallet() {
        DetectionProperties cooldownProperties = new DetectionProperties(
                DetectionProperties.DetectionTransport.SYNC,
                new BigDecimal("100.0"), null, 3, 10, 0, 15, 30, List.of(), List.of());
        DetectionThresholdsProvider cooldownThresholds = () -> DetectionThresholds.fromProperties(cooldownProperties);
        com.chainwatch.backend.transaction.repository.TransactionRepository transactionRepository =
                org.mockito.Mockito.mock(com.chainwatch.backend.transaction.repository.TransactionRepository.class);
        DetectionService service = new DetectionService(
                List.of(new com.chainwatch.backend.detection.rule.RapidTransferDetectionRule(
                        cooldownThresholds,
                        () -> new com.chainwatch.backend.detection.config.DetectionAddressLists(List.of(), List.of()),
                        transactionRepository)),
                cooldownThresholds,
                detectionEventRepository,
                kafkaProducer,
                new ChainWatchMetrics(new SimpleMeterRegistry()),
                objectMapper
        );
        when(detectionEventRepository.existsDetectedSince(
                org.mockito.ArgumentMatchers.eq("0xfrom"),
                org.mockito.ArgumentMatchers.eq(EventType.RAPID_TRANSFER),
                any()))
                .thenReturn(true);

        service.analyzeTransaction(transaction(BigDecimal.ONE));

        verify(transactionRepository, never()).countRecentTransfersFromAddress(anyString(), any());
        verify(detectionEventRepository, never()).save(any());
    }

    /** 거래가 많은 관심 주소는 cooldown 동안 1건으로 묶인다. 수신 쪽으로 일치해도 그 주소 기준으로 억제한다. */
    @Test
    void cooldownSuppressesRepeatedWatchlistEventsForMatchedAddress() {
        DetectionProperties cooldownProperties = new DetectionProperties(
                DetectionProperties.DetectionTransport.SYNC,
                new BigDecimal("100.0"), null, 0, 10, 0, 15, 30, List.of("0xTO"), List.of());
        DetectionThresholdsProvider cooldownThresholds = () -> DetectionThresholds.fromProperties(cooldownProperties);
        DetectionService service = new DetectionService(
                List.of(new com.chainwatch.backend.detection.rule.WatchlistActivityDetectionRule(
                        () -> new com.chainwatch.backend.detection.config.DetectionAddressLists(
                                List.of("0xTO"), List.of()))),
                cooldownThresholds,
                detectionEventRepository,
                kafkaProducer,
                new ChainWatchMetrics(new SimpleMeterRegistry()),
                objectMapper
        );
        when(detectionEventRepository.existsDetectedSince(
                org.mockito.ArgumentMatchers.eq("0xto"),
                org.mockito.ArgumentMatchers.eq(EventType.WHALE_ACTIVITY),
                any()))
                .thenReturn(false, true);
        when(detectionEventRepository.existsByTransactionIdAndEventType(any(), any())).thenReturn(false);
        when(detectionEventRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.analyzeTransaction(transaction(BigDecimal.ONE));
        service.analyzeTransaction(transaction(BigDecimal.ONE));

        ArgumentCaptor<DetectionEvent> captor = ArgumentCaptor.forClass(DetectionEvent.class);
        verify(detectionEventRepository).save(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo(EventType.WHALE_ACTIVITY);
        assertThat(captor.getValue().getSummary()).contains("관심 주소").contains("입금");
    }

    /** cooldown 창에 기존 이벤트가 없으면 룰이 평소대로 평가·발화한다. */
    @Test
    void cooldownAllowsRuleWhenNoRecentEventExists() {
        DetectionProperties cooldownProperties = new DetectionProperties(
                DetectionProperties.DetectionTransport.SYNC,
                new BigDecimal("100.0"), null, 3, 10, 0, 15, 30, List.of(), List.of());
        DetectionThresholdsProvider cooldownThresholds = () -> DetectionThresholds.fromProperties(cooldownProperties);
        com.chainwatch.backend.transaction.repository.TransactionRepository transactionRepository =
                org.mockito.Mockito.mock(com.chainwatch.backend.transaction.repository.TransactionRepository.class);
        DetectionService service = new DetectionService(
                List.of(new com.chainwatch.backend.detection.rule.RapidTransferDetectionRule(
                        cooldownThresholds,
                        () -> new com.chainwatch.backend.detection.config.DetectionAddressLists(List.of(), List.of()),
                        transactionRepository)),
                cooldownThresholds,
                detectionEventRepository,
                kafkaProducer,
                new ChainWatchMetrics(new SimpleMeterRegistry()),
                objectMapper
        );
        when(detectionEventRepository.existsDetectedSince(
                anyString(), any(), any())).thenReturn(false);
        when(transactionRepository.countRecentTransfersFromAddress(anyString(), any())).thenReturn(5L);
        when(detectionEventRepository.existsByTransactionIdAndEventType(any(), any())).thenReturn(false);
        when(detectionEventRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.analyzeTransaction(transaction(BigDecimal.ONE));

        ArgumentCaptor<DetectionEvent> captor = ArgumentCaptor.forClass(DetectionEvent.class);
        verify(detectionEventRepository).save(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo(EventType.RAPID_TRANSFER);
    }

    /** 같은 지갑·같은 규칙의 열린 이벤트가 있으면 새 이벤트 대신 그 이벤트에 재탐지로 합치고 처리 이력에 거래를 남긴다. */
    @Test
    void mergesRedetectionIntoOpenEventInsteadOfCreatingNewOne() {
        EventActivityRepository activities = org.mockito.Mockito.mock(EventActivityRepository.class);
        detectionService.setEventActivityRepository(activities);
        DetectionEvent open = openEvent(42L, RiskLevel.HIGH);
        when(detectionEventRepository.existsByTransactionIdAndEventType(any(), any())).thenReturn(false);
        when(detectionEventRepository.findOpenByWalletAndTypeOldestFirst(
                org.mockito.ArgumentMatchers.eq("0xto"), org.mockito.ArgumentMatchers.eq(EventType.LARGE_TRANSFER),
                any(), any()))
                .thenReturn(List.of(open));

        detectionService.analyzeTransaction(transaction(new BigDecimal("250")));

        assertThat(open.getRedetectionCount()).isEqualTo(1);
        assertThat(open.getLastDetectedAt()).isAfter(open.getDetectedAt());
        verify(detectionEventRepository).save(open);
        verify(kafkaProducer, never()).publishDetectedEvent(any(), anyString());
        ArgumentCaptor<EventActivity> activity = ArgumentCaptor.forClass(EventActivity.class);
        verify(activities).save(activity.capture());
        assertThat(activity.getValue().getEventId()).isEqualTo(42L);
        assertThat(activity.getValue().getType()).isEqualTo(EventActivity.TYPE_REDETECTED);
        assertThat(activity.getValue().getActor()).isEqualTo(EventActivity.SYSTEM_ACTOR);
        assertThat(activity.getValue().getDetail()).contains("0xtx");
    }

    /** 같은 거래를 다시 처리해도(재전달·재수집) 재탐지는 한 번만 센다. */
    @Test
    void sameTransactionRedetectionIsRecordedOnce() {
        EventActivityRepository activities = org.mockito.Mockito.mock(EventActivityRepository.class);
        detectionService.setEventActivityRepository(activities);
        DetectionEvent open = openEvent(42L, RiskLevel.HIGH);
        when(detectionEventRepository.existsByTransactionIdAndEventType(any(), any())).thenReturn(false);
        when(detectionEventRepository.findOpenByWalletAndTypeOldestFirst(anyString(), any(), any(), any()))
                .thenReturn(List.of(open));
        when(activities.existsByEventIdAndTypeAndDetailContaining(42L, EventActivity.TYPE_REDETECTED, "0xtx"))
                .thenReturn(true);

        detectionService.analyzeTransaction(transaction(new BigDecimal("250")));

        assertThat(open.getRedetectionCount()).isZero();
        verify(detectionEventRepository, never()).save(any());
        verify(activities, never()).save(any());
    }

    /** 대표 이벤트는 이번 탐지와 위험도가 같거나 높은 것만 고른다. 높은 위험도의 탐지가 낮은 이벤트에 묻히지 않게 한다. */
    @Test
    void looksForMergeTargetOnlyAtSameOrHigherRiskExcludingCritical() {
        when(detectionEventRepository.existsByTransactionIdAndEventType(any(), any())).thenReturn(false);
        when(detectionEventRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        detectionService.analyzeTransaction(transaction(new BigDecimal("250")));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.Collection<RiskLevel>> levels = ArgumentCaptor.forClass(java.util.Collection.class);
        verify(detectionEventRepository).findOpenByWalletAndTypeOldestFirst(
                org.mockito.ArgumentMatchers.eq("0xto"), org.mockito.ArgumentMatchers.eq(EventType.LARGE_TRANSFER),
                levels.capture(), any());
        assertThat(levels.getValue()).containsExactly(RiskLevel.HIGH);
        // 열린 이벤트가 없으면 평소처럼 새 이벤트를 만든다.
        verify(kafkaProducer).publishDetectedEvent(any(), anyString());
    }

    private DetectionEvent openEvent(Long id, RiskLevel riskLevel) {
        DetectionEvent event = new DetectionEvent(EventType.LARGE_TRANSFER, riskLevel, 85, "대규모 이체",
                "0xto", Instant.now().minusSeconds(3600), null);
        org.springframework.test.util.ReflectionTestUtils.setField(event, "id", id);
        return event;
    }

    private Transaction transaction(BigDecimal amount) {
        return new Transaction("0xtx", "0xfrom", "0xto", amount, BigDecimal.ZERO, 100L, Instant.now(), null);
    }
}
