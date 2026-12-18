package com.chainwatch.backend.detection.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chainwatch.backend.audit.service.AuditLogService;
import com.chainwatch.backend.detection.api.DetectionThresholdUpdateRequest;
import com.chainwatch.backend.detection.config.DetectionAddressLists;
import com.chainwatch.backend.detection.config.DetectionProperties;
import com.chainwatch.backend.detection.config.DetectionThresholds;
import com.chainwatch.backend.detection.domain.DetectionThresholdSettings;
import com.chainwatch.backend.detection.repository.DetectionThresholdSettingsRepository;
import com.chainwatch.backend.detection.rule.LargeTransferDetectionRule;
import com.chainwatch.backend.transaction.domain.Transaction;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 탐지 기준 런타임 변경 규칙. 저장소를 mock으로 두어 공유 테스트 DB의 단일 설정 행을 건드리지 않는다.
 */
class DetectionThresholdSettingsServiceTest {

    private static final String ADDRESS_A = "0x" + "a".repeat(40);
    private static final String ADDRESS_B = "0x" + "b".repeat(40);
    private static final String YML_WATCHLIST = "0x" + "1".repeat(40);
    private static final String YML_EXCHANGE = "0x" + "2".repeat(40);

    private final DetectionProperties properties = new DetectionProperties(
            DetectionProperties.DetectionTransport.SYNC,
            new BigDecimal("100.0"),
            new BigDecimal("50.0"),
            20,
            10,
            20,
            15,
            30,
            List.of(YML_WATCHLIST),
            List.of(YML_EXCHANGE)
    );

    private final DetectionThresholdSettingsRepository repository = mock(DetectionThresholdSettingsRepository.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private DetectionThresholdSettingsService loadedService() {
        DetectionThresholdSettingsService service =
                new DetectionThresholdSettingsService(properties, repository, auditLogService);
        service.load();
        return service;
    }

    private static DetectionThresholdUpdateRequest thresholds(
            String largeTransfer, String exchangeFlow, Integer rapidCount, Long rapidWindow,
            Integer fanOutRecipients, Long fanOutWindow, Long cooldown
    ) {
        return new DetectionThresholdUpdateRequest(
                largeTransfer == null ? null : new BigDecimal(largeTransfer),
                exchangeFlow == null ? null : new BigDecimal(exchangeFlow),
                rapidCount, rapidWindow, fanOutRecipients, fanOutWindow, cooldown, null, null);
    }

    private static DetectionThresholdUpdateRequest largeTransfer(String value) {
        return thresholds(value, null, null, null, null, null, null);
    }

    private static DetectionThresholdUpdateRequest addresses(List<String> watchlist, List<String> exchange) {
        return new DetectionThresholdUpdateRequest(null, null, null, null, null, null, null, watchlist, exchange);
    }

    private DetectionThresholdSettings savedSettings() {
        ArgumentCaptor<DetectionThresholdSettings> captor = ArgumentCaptor.forClass(DetectionThresholdSettings.class);
        verify(repository).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void startsFromYmlValuesWhenNothingIsStored() {
        DetectionThresholdSettingsService service = loadedService();

        assertThat(service.current()).isEqualTo(DetectionThresholds.fromProperties(properties));
        assertThat(service.currentAddresses().watchlistAddresses()).containsExactly(YML_WATCHLIST);
        assertThat(service.currentAddresses().exchangeAddresses()).containsExactly(YML_EXCHANGE);
        assertThat(service.lastUpdate()).isNull();
    }

    @Test
    void storedRowWinsOverYmlAfterRestart() {
        DetectionThresholds stored = new DetectionThresholds(
                new BigDecimal("777.0000"), new BigDecimal("66.0000"), 7, 8, 9, 11, 12);
        Instant updatedAt = Instant.parse("2026-05-01T00:00:00Z");
        when(repository.findById(DetectionThresholdSettings.SINGLETON_ID)).thenReturn(Optional.of(
                new DetectionThresholdSettings(
                        stored, new DetectionAddressLists(List.of(ADDRESS_A), List.of()), "ops-admin", updatedAt)));

        DetectionThresholdSettingsService service = loadedService();

        assertThat(service.current()).isEqualTo(stored);
        assertThat(service.currentAddresses().watchlistAddresses()).containsExactly(ADDRESS_A);
        // 관리자가 비운 목록은 yml 목록으로 되살아나지 않는다
        assertThat(service.currentAddresses().exchangeAddresses()).isEmpty();
        assertThat(service.lastUpdate().updatedBy()).isEqualTo("ops-admin");
        assertThat(service.lastUpdate().updatedAt()).isEqualTo(updatedAt);
    }

    @Test
    void validUpdateIsPersistedAndKeepsUntouchedFields() {
        DetectionThresholdSettingsService service = loadedService();

        service.update(thresholds("250.5", null, 30, null, null, null, 0L));

        DetectionThresholds expected = new DetectionThresholds(
                new BigDecimal("250.5"), new BigDecimal("50.0"), 30, 10, 20, 15, 0);
        assertThat(savedSettings().toThresholds()).isEqualTo(expected);
        assertThat(service.current()).isEqualTo(expected);
        // 주소 목록을 보내지 않았으면 그대로 저장된다
        assertThat(service.currentAddresses().watchlistAddresses()).containsExactly(YML_WATCHLIST);
        assertThat(service.currentAddresses().exchangeAddresses()).containsExactly(YML_EXCHANGE);
    }

    @Test
    void updateTakesEffectOnRuleEvaluationImmediately() {
        DetectionThresholdSettingsService service = loadedService();
        LargeTransferDetectionRule rule = new LargeTransferDetectionRule(service);
        Transaction transaction = new Transaction(
                "0xtx", "0xfrom", "0xto", new BigDecimal("150"), BigDecimal.ZERO, 100L, Instant.now(), null);
        assertThat(rule.evaluate(transaction)).isPresent();

        service.update(largeTransfer("200"));

        assertThat(rule.evaluate(transaction)).isEmpty();
    }

    @Test
    void updateAppliesToExistingRowInsteadOfCreatingAnother() {
        DetectionThresholdSettings existing = new DetectionThresholdSettings(
                DetectionThresholds.fromProperties(properties),
                DetectionAddressLists.fromProperties(properties), "earlier-admin", Instant.parse("2026-01-01T00:00:00Z"));
        when(repository.findById(DetectionThresholdSettings.SINGLETON_ID)).thenReturn(Optional.of(existing));
        DetectionThresholdSettingsService service = loadedService();

        service.update(largeTransfer("300"));

        assertThat(savedSettings()).isSameAs(existing);
        assertThat(existing.toThresholds().largeTransferThresholdEth()).isEqualByComparingTo("300");
    }

    @Test
    void recordsActorAndChangedFieldsInAuditLog() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("policy-admin", null, List.of()));
        DetectionThresholdSettingsService service = loadedService();

        service.update(thresholds("250", null, null, null, 25, null, null));

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditLogService).record(
                eq(DetectionThresholdSettingsService.AUDIT_ACTION), eq("DETECTION_RULES"), eq("thresholds"),
                detail.capture());
        assertThat(detail.getValue())
                .contains("largeTransferThresholdEth 100.0→250")
                .contains("fanOutThresholdRecipients 20→25")
                // 바뀌지 않은 값은 적지 않는다
                .doesNotContain("exchangeFlowThresholdEth")
                .doesNotContain("rapidTransferThresholdCount");
        assertThat(savedSettings().getUpdatedBy()).isEqualTo("policy-admin");
        assertThat(service.lastUpdate().updatedBy()).isEqualTo("policy-admin");
    }

    @Test
    void sameNumberWithDifferentScaleIsNotReportedAsChange() {
        DetectionThresholdSettingsService service = loadedService();

        service.update(largeTransfer("100.0000"));

        verify(auditLogService).record(anyString(), anyString(), anyString(), eq("변경 없음"));
    }

    @Test
    void auditLogSummarizesAddressListChangesByCount() {
        DetectionThresholdSettingsService service = loadedService();

        service.update(addresses(List.of(ADDRESS_A, ADDRESS_B), null));

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditLogService).record(anyString(), anyString(), anyString(), detail.capture());
        // 기존 1개가 빠지고 2개가 들어왔다. 주소 원문은 감사 로그에 나열하지 않는다.
        assertThat(detail.getValue()).isEqualTo("watchlistAddresses 1→2개 (+2/-1)");
    }

    @Test
    void rejectsZeroAndNegativeEthThresholds() {
        DetectionThresholdSettingsService service = loadedService();

        for (String invalid : List.of("0", "0.0", "-0.0001", "-100")) {
            assertRejected(service, largeTransfer(invalid));
            assertRejected(service, thresholds(null, invalid, null, null, null, null, null));
        }
    }

    @Test
    void ethThresholdUpperBoundIsInclusive() {
        DetectionThresholdSettingsService service = loadedService();

        assertRejected(service, largeTransfer("1000000000.0001"));
        assertRejected(service, thresholds(null, "1000000001", null, null, null, null, null));

        service.update(thresholds("1000000000", "1000000000", null, null, null, null, null));
        assertThat(service.current().largeTransferThresholdEth()).isEqualByComparingTo("1000000000");
        assertThat(service.current().exchangeFlowThresholdEth()).isEqualByComparingTo("1000000000");
    }

    @Test
    void rejectsCountsAndWindowsOutsideRange() {
        DetectionThresholdSettingsService service = loadedService();

        // 기준 횟수 1 이하는 모든 거래가 발화하므로 받지 않는다
        assertRejected(service, thresholds(null, null, 1, null, null, null, null));
        assertRejected(service, thresholds(null, null, 0, null, null, null, null));
        assertRejected(service, thresholds(null, null, -5, null, null, null, null));
        assertRejected(service, thresholds(null, null, 100_001, null, null, null, null));
        assertRejected(service, thresholds(null, null, null, 0L, null, null, null));
        assertRejected(service, thresholds(null, null, null, 1_441L, null, null, null));
        assertRejected(service, thresholds(null, null, null, null, 1, null, null));
        assertRejected(service, thresholds(null, null, null, null, 100_001, null, null));
        assertRejected(service, thresholds(null, null, null, null, null, 0L, null));
        assertRejected(service, thresholds(null, null, null, null, null, 1_441L, null));
        assertRejected(service, thresholds(null, null, null, null, null, null, -1L));
        assertRejected(service, thresholds(null, null, null, null, null, null, 10_081L));
    }

    @Test
    void acceptsValuesExactlyAtRangeEdges() {
        DetectionThresholdSettingsService service = loadedService();

        service.update(thresholds("0.0001", "0.0001", 2, 1L, 2, 1L, 0L));
        assertThat(service.current()).isEqualTo(new DetectionThresholds(
                new BigDecimal("0.0001"), new BigDecimal("0.0001"), 2, 1, 2, 1, 0));

        service.update(thresholds(null, null, 100_000, 1_440L, 100_000, 1_440L, 10_080L));
        assertThat(service.current().rapidTransferThresholdCount()).isEqualTo(100_000);
        assertThat(service.current().rapidTransferWindowMinutes()).isEqualTo(1_440);
        assertThat(service.current().fanOutThresholdRecipients()).isEqualTo(100_000);
        assertThat(service.current().fanOutWindowMinutes()).isEqualTo(1_440);
        assertThat(service.current().ruleCooldownMinutes()).isEqualTo(10_080);
    }

    @Test
    void oneInvalidFieldRejectsTheWholeRequest() {
        DetectionThresholdSettingsService service = loadedService();

        // 앞 필드는 유효해도 일부만 반영되면 안 된다
        assertRejected(service, thresholds("500", null, null, null, null, null, -1L));
    }

    @Test
    void normalizesAddressLists() {
        DetectionThresholdSettingsService service = loadedService();
        List<String> watchlist = new ArrayList<>();
        watchlist.add("  0x" + "A".repeat(40) + "  ");
        watchlist.add(ADDRESS_A);
        watchlist.add("");
        watchlist.add(null);
        watchlist.add(ADDRESS_B);

        service.update(addresses(watchlist, null));

        // 앞뒤 공백 제거, 소문자, 중복·빈 값 제거, 입력 순서 유지
        assertThat(service.currentAddresses().watchlistAddresses()).containsExactly(ADDRESS_A, ADDRESS_B);
        assertThat(savedSettings().toAddressLists().watchlistAddresses()).containsExactly(ADDRESS_A, ADDRESS_B);
        assertThat(service.currentAddresses().exchangeAddresses()).containsExactly(YML_EXCHANGE);
    }

    @Test
    void emptyListClearsAddressesWhileNullKeepsThem() {
        DetectionThresholdSettingsService service = loadedService();

        service.update(addresses(List.of(), null));

        assertThat(service.currentAddresses().watchlistAddresses()).isEmpty();
        assertThat(service.currentAddresses().exchangeAddresses()).containsExactly(YML_EXCHANGE);
    }

    @Test
    void rejectsMalformedAddresses() {
        DetectionThresholdSettingsService service = loadedService();

        for (String invalid : List.of(
                "0x1234",
                "a".repeat(40),
                "0x" + "g".repeat(40),
                "0x" + "a".repeat(41),
                "0X" + "a".repeat(40),
                "CONTRACT_CREATION",
                ADDRESS_A + "," + ADDRESS_B)) {
            assertRejected(service, addresses(List.of(ADDRESS_B, invalid), null));
            assertRejected(service, addresses(null, List.of(invalid)));
        }
    }

    @Test
    void longInvalidAddressIsTruncatedInErrorMessage() {
        DetectionThresholdSettingsService service = loadedService();
        String huge = "x".repeat(5_000);

        assertThatThrownBy(() -> service.update(addresses(List.of(huge), null)))
                .isInstanceOf(IllegalArgumentException.class)
                .satisfies(exception -> assertThat(exception.getMessage().length()).isLessThan(200));
    }

    @Test
    void addressListLimitIsFiveHundredEntries() {
        DetectionThresholdSettingsService service = loadedService();

        assertRejected(service, addresses(Collections.nCopies(501, ADDRESS_A), null));
        assertRejected(service, addresses(null, Collections.nCopies(501, ADDRESS_A)));

        service.update(addresses(Collections.nCopies(500, ADDRESS_A), null));
        assertThat(service.currentAddresses().watchlistAddresses()).containsExactly(ADDRESS_A);
    }

    @Test
    void failedSaveLeavesRuntimeValuesUnchanged() {
        // DB 저장이 실패했는데 메모리 값만 바뀌면 재기동 때 조용히 되돌아간다
        DetectionThresholdSettingsService service = loadedService();
        DetectionThresholds before = service.current();
        when(repository.save(any(DetectionThresholdSettings.class)))
                .thenThrow(new IllegalStateException("simulated save failure"));

        assertThatThrownBy(() -> service.update(largeTransfer("900")))
                .isInstanceOf(IllegalStateException.class);

        assertThat(service.current()).isEqualTo(before);
        assertThat(service.lastUpdate()).isNull();
    }

    /** 거부된 요청은 저장·감사 기록·런타임 값 어느 것도 바꾸지 않아야 한다. */
    private void assertRejected(DetectionThresholdSettingsService service, DetectionThresholdUpdateRequest request) {
        DetectionThresholds thresholdsBefore = service.current();
        DetectionAddressLists addressesBefore = service.currentAddresses();
        DetectionThresholdSettingsService.DetectionThresholdMeta metaBefore = service.lastUpdate();

        assertThatThrownBy(() -> service.update(request)).isInstanceOf(IllegalArgumentException.class);

        assertThat(service.current()).isEqualTo(thresholdsBefore);
        assertThat(service.currentAddresses()).isEqualTo(addressesBefore);
        assertThat(service.lastUpdate()).isEqualTo(metaBefore);
        verify(repository, never()).save(any(DetectionThresholdSettings.class));
        verify(auditLogService, never()).record(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void rejectsEthThresholdFinerThanTheStoredScale() {
        // 0.00001은 numeric(19,4)에 0으로 저장된다.
        DetectionThresholdSettingsService service = loadedService();

        assertRejected(service, largeTransfer("0.00001"));
        assertRejected(service, thresholds(null, "1.00005", null, null, null, null, null));
    }
}
