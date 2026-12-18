package com.chainwatch.backend.detection.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.chainwatch.backend.detection.config.DetectionAddressLists;
import com.chainwatch.backend.detection.config.DetectionAddressListsProvider;
import com.chainwatch.backend.detection.config.DetectionThresholds;
import com.chainwatch.backend.detection.config.DetectionThresholdsProvider;
import com.chainwatch.backend.detection.domain.DetectionCommand;
import com.chainwatch.backend.event.domain.EventType;
import com.chainwatch.backend.event.domain.RiskLevel;
import com.chainwatch.backend.transaction.domain.Transaction;
import com.chainwatch.backend.transaction.repository.TransactionRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 각 룰의 경계값(기준과 같음·바로 아래·바로 위), 0 금액, 비활성 기준, 컨트랙트 생성 거래를 확인한다.
 * 근거(evidence) 내용은 DetectionRuleEvidenceTest가 본다.
 */
class DetectionRuleBoundaryTest {

    private static final String EXCHANGE = "0xexchange";
    private static final String WATCHED = "0xwatched";
    /** 수집기가 컨트랙트 생성 거래의 받는 주소 자리에 넣는 표식 */
    private static final String CONTRACT_CREATION = "CONTRACT_CREATION";
    private static final Instant TX_TIME = Instant.parse("2026-06-01T12:00:00Z");

    private DetectionThresholds current = new DetectionThresholds(
            new BigDecimal("100.0"), new BigDecimal("50.0"), 3, 10, 5, 15, 0);
    private DetectionAddressLists lists = new DetectionAddressLists(List.of(WATCHED), List.of(EXCHANGE));

    private final DetectionThresholdsProvider thresholds = () -> current;
    private final DetectionAddressListsProvider addressLists = () -> lists;
    private final TransactionRepository transactionRepository = mock(TransactionRepository.class);

    private Transaction transaction(String from, String to, String amount) {
        return new Transaction("0xtx", from, to, new BigDecimal(amount), BigDecimal.ZERO, 100L, TX_TIME, null);
    }

    // ---- LARGE_TRANSFER ----

    @Test
    void largeTransferFiresExactlyAtThreshold() {
        LargeTransferDetectionRule rule = new LargeTransferDetectionRule(thresholds);

        DetectionCommand command = rule.evaluate(transaction("0xfrom", "0xto", "100")).orElseThrow();

        assertThat(command.eventType()).isEqualTo(EventType.LARGE_TRANSFER);
        assertThat(command.riskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(command.riskScore()).isEqualTo(85);
        assertThat(command.walletAddress()).isEqualTo("0xto");
    }

    @Test
    void largeTransferComparesByValueNotScale() {
        LargeTransferDetectionRule rule = new LargeTransferDetectionRule(thresholds);

        // DB를 거친 금액은 소수 18자리로 온다. 자릿수가 달라도 같은 값이면 기준에 도달한 것이다.
        assertThat(rule.evaluate(transaction("0xfrom", "0xto", "100.000000000000000000"))).isPresent();
    }

    @Test
    void largeTransferStaysQuietOneWeiBelowThreshold() {
        LargeTransferDetectionRule rule = new LargeTransferDetectionRule(thresholds);

        assertThat(rule.evaluate(transaction("0xfrom", "0xto", "99.999999999999999999"))).isEmpty();
    }

    @Test
    void largeTransferFiresOneWeiAboveThreshold() {
        LargeTransferDetectionRule rule = new LargeTransferDetectionRule(thresholds);

        assertThat(rule.evaluate(transaction("0xfrom", "0xto", "100.000000000000000001"))).isPresent();
    }

    @Test
    void largeTransferIgnoresZeroValueTransaction() {
        LargeTransferDetectionRule rule = new LargeTransferDetectionRule(thresholds);

        assertThat(rule.evaluate(transaction("0xfrom", "0xto", "0"))).isEmpty();
    }

    @Test
    void largeTransferIsOffWhenThresholdIsMissing() {
        current = new DetectionThresholds(null, new BigDecimal("50.0"), 3, 10, 5, 15, 0);
        LargeTransferDetectionRule rule = new LargeTransferDetectionRule(thresholds);

        assertThat(rule.evaluate(transaction("0xfrom", "0xto", "1000000"))).isEmpty();
    }

    @Test
    void largeTransferReadsThresholdOnEveryEvaluation() {
        LargeTransferDetectionRule rule = new LargeTransferDetectionRule(thresholds);
        Transaction transaction = transaction("0xfrom", "0xto", "150");
        assertThat(rule.evaluate(transaction)).isPresent();

        // 관리자가 기준을 올리면 재기동 없이 다음 거래부터 적용된다
        current = new DetectionThresholds(new BigDecimal("200"), new BigDecimal("50.0"), 3, 10, 5, 15, 0);

        assertThat(rule.evaluate(transaction)).isEmpty();
    }

    @Test
    void largeTransferToContractCreationDoesNotShowMarkerAsAddress() {
        LargeTransferDetectionRule rule = new LargeTransferDetectionRule(thresholds);

        DetectionCommand command = rule.evaluate(transaction("0xdeployer", CONTRACT_CREATION, "500")).orElseThrow();

        assertThat(command.summary()).contains("컨트랙트 생성").contains("500").doesNotContain(CONTRACT_CREATION);
    }

    @Test
    void largeTransferHasNoWalletCooldown() {
        // 단건이 그 자체로 의미 있는 룰이라 지갑 단위 억제 대상이 아니다
        assertThat(new LargeTransferDetectionRule(thresholds).cooldownEventType()).isNull();
    }

    // ---- EXCHANGE_FLOW ----

    @Test
    void exchangeFlowBoundaryAroundThreshold() {
        ExchangeFlowDetectionRule rule = new ExchangeFlowDetectionRule(addressLists, thresholds);

        assertThat(rule.evaluate(transaction("0xuser", EXCHANGE, "49.999999999999999999"))).isEmpty();
        assertThat(rule.evaluate(transaction("0xuser", EXCHANGE, "50"))).isPresent();
        assertThat(rule.evaluate(transaction("0xuser", EXCHANGE, "50.000000000000000001"))).isPresent();
        assertThat(rule.evaluate(transaction("0xuser", EXCHANGE, "0"))).isEmpty();
    }

    @Test
    void exchangeFlowIgnoresLargeTransferBetweenUnregisteredWallets() {
        ExchangeFlowDetectionRule rule = new ExchangeFlowDetectionRule(addressLists, thresholds);

        assertThat(rule.evaluate(transaction("0xuser", "0xother", "5000"))).isEmpty();
    }

    @Test
    void exchangeFlowScoresInboundHigherThanOutbound() {
        ExchangeFlowDetectionRule rule = new ExchangeFlowDetectionRule(addressLists, thresholds);

        DetectionCommand inbound = rule.evaluate(transaction("0xuser", EXCHANGE, "80")).orElseThrow();
        DetectionCommand outbound = rule.evaluate(transaction(EXCHANGE, "0xuser", "80")).orElseThrow();

        assertThat(inbound.riskScore()).isEqualTo(88);
        assertThat(inbound.walletAddress()).isEqualTo(EXCHANGE);
        assertThat(outbound.riskScore()).isEqualTo(78);
        assertThat(outbound.walletAddress()).isEqualTo(EXCHANGE);
    }

    @Test
    void exchangeFlowMatchesAddressesCaseInsensitively() {
        // 체인에서 온 주소는 체크섬(대소문자 혼합) 표기일 수 있다
        ExchangeFlowDetectionRule rule = new ExchangeFlowDetectionRule(addressLists, thresholds);

        DetectionCommand command = rule.evaluate(transaction("0xuser", "0xEXCHANGE", "80")).orElseThrow();

        assertThat(command.walletAddress()).isEqualTo("0xEXCHANGE");
        assertThat(command.evidence()).containsEntry("direction", "INBOUND");
    }

    @Test
    void exchangeFlowBetweenTwoOwnWalletsCountsAsInbound() {
        lists = new DetectionAddressLists(List.of(), List.of(EXCHANGE, "0xexchange2"));
        ExchangeFlowDetectionRule rule = new ExchangeFlowDetectionRule(addressLists, thresholds);

        DetectionCommand command = rule.evaluate(transaction(EXCHANGE, "0xexchange2", "80")).orElseThrow();

        assertThat(command.evidence()).containsEntry("direction", "INBOUND");
        assertThat(command.walletAddress()).isEqualTo("0xexchange2");
        assertThat(command.evidence()).containsEntry("counterpartyAddress", EXCHANGE);
    }

    @Test
    void exchangeFlowIsOffWhenNoExchangeAddressIsRegisteredOrThresholdMissing() {
        ExchangeFlowDetectionRule rule = new ExchangeFlowDetectionRule(addressLists, thresholds);

        lists = new DetectionAddressLists(List.of(WATCHED), List.of());
        assertThat(rule.evaluate(transaction("0xuser", EXCHANGE, "80"))).isEmpty();

        lists = new DetectionAddressLists(List.of(WATCHED), null);
        assertThat(rule.evaluate(transaction("0xuser", EXCHANGE, "80"))).isEmpty();

        lists = new DetectionAddressLists(List.of(WATCHED), List.of(EXCHANGE));
        current = new DetectionThresholds(new BigDecimal("100.0"), null, 3, 10, 5, 15, 0);
        assertThat(rule.evaluate(transaction("0xuser", EXCHANGE, "80"))).isEmpty();
    }

    @Test
    void exchangeFlowHandlesContractCreationFromOwnWallet() {
        ExchangeFlowDetectionRule rule = new ExchangeFlowDetectionRule(addressLists, thresholds);

        DetectionCommand command = rule.evaluate(transaction(EXCHANGE, CONTRACT_CREATION, "80")).orElseThrow();

        assertThat(command.evidence()).containsEntry("direction", "OUTBOUND");
        assertThat(command.walletAddress()).isEqualTo(EXCHANGE);
    }

    // ---- RAPID_TRANSFER ----

    @Test
    void rapidTransferBoundaryAroundThresholdCount() {
        RapidTransferDetectionRule rule =
                new RapidTransferDetectionRule(thresholds, addressLists, transactionRepository);
        Transaction transaction = transaction("0xburst", "0xto", "1");

        when(transactionRepository.countRecentTransfersFromAddress(anyString(), any())).thenReturn(2L);
        assertThat(rule.evaluate(transaction)).isEmpty();

        when(transactionRepository.countRecentTransfersFromAddress(anyString(), any())).thenReturn(3L);
        DetectionCommand atThreshold = rule.evaluate(transaction).orElseThrow();
        assertThat(atThreshold.eventType()).isEqualTo(EventType.RAPID_TRANSFER);
        assertThat(atThreshold.riskLevel()).isEqualTo(RiskLevel.MEDIUM);
        assertThat(atThreshold.riskScore()).isEqualTo(72);
        assertThat(atThreshold.walletAddress()).isEqualTo("0xburst");

        when(transactionRepository.countRecentTransfersFromAddress(anyString(), any())).thenReturn(4L);
        assertThat(rule.evaluate(transaction)).isPresent();
    }

    @Test
    void rapidTransferCountsFromWindowStartRelativeToTransactionTime() {
        RapidTransferDetectionRule rule =
                new RapidTransferDetectionRule(thresholds, addressLists, transactionRepository);
        when(transactionRepository.countRecentTransfersFromAddress(anyString(), any())).thenReturn(3L);

        DetectionCommand command = rule.evaluate(transaction("0xburst", "0xto", "1")).orElseThrow();

        // 창은 서버 현재 시각이 아니라 거래 시각 기준이다(밀린 블록을 따라잡을 때도 같은 판정)
        verify(transactionRepository).countRecentTransfersFromAddress("0xburst", TX_TIME.minusSeconds(600));
        assertThat(command.evidence()).containsEntry("windowStart", "2026-06-01T11:50:00Z");
    }

    @Test
    void rapidTransferIsOffWhenThresholdCountIsOneOrLess() {
        RapidTransferDetectionRule rule =
                new RapidTransferDetectionRule(thresholds, addressLists, transactionRepository);
        when(transactionRepository.countRecentTransfersFromAddress(anyString(), any())).thenReturn(1_000L);

        for (int disabled : List.of(1, 0, -1)) {
            current = new DetectionThresholds(new BigDecimal("100.0"), new BigDecimal("50.0"), disabled, 10, 5, 15, 0);
            assertThat(rule.evaluate(transaction("0xburst", "0xto", "1"))).isEmpty();
        }
        // 꺼진 룰은 집계 쿼리도 보내지 않는다
        verifyNoInteractions(transactionRepository);
    }

    @Test
    void rapidTransferFiresRegardlessOfAmountAndForContractCreation() {
        RapidTransferDetectionRule rule =
                new RapidTransferDetectionRule(thresholds, addressLists, transactionRepository);
        when(transactionRepository.countRecentTransfersFromAddress(anyString(), any())).thenReturn(3L);

        assertThat(rule.evaluate(transaction("0xburst", "0xto", "0"))).isPresent();
        assertThat(rule.evaluate(transaction("0xburst", CONTRACT_CREATION, "0"))).isPresent();
    }

    @Test
    void rapidTransferCooldownIsPerSenderWallet() {
        RapidTransferDetectionRule rule =
                new RapidTransferDetectionRule(thresholds, addressLists, transactionRepository);

        assertThat(rule.cooldownEventType()).isEqualTo(EventType.RAPID_TRANSFER);
        assertThat(rule.cooldownWalletAddress(transaction("0xburst", "0xto", "1"))).isEqualTo("0xburst");
    }

    // ---- FAN_OUT ----

    @Test
    void fanOutBoundaryAroundRecipientThreshold() {
        FanOutDetectionRule rule = new FanOutDetectionRule(thresholds, addressLists, transactionRepository);
        Transaction transaction = transaction("0xsplitter", "0xr1", "1");

        when(transactionRepository.countDistinctRecipientsFromAddress(anyString(), any())).thenReturn(4L);
        assertThat(rule.evaluate(transaction)).isEmpty();

        when(transactionRepository.countDistinctRecipientsFromAddress(anyString(), any())).thenReturn(5L);
        DetectionCommand atThreshold = rule.evaluate(transaction).orElseThrow();
        assertThat(atThreshold.riskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(atThreshold.riskScore()).isEqualTo(78);
        assertThat(atThreshold.walletAddress()).isEqualTo("0xsplitter");

        when(transactionRepository.countDistinctRecipientsFromAddress(anyString(), any())).thenReturn(6L);
        assertThat(rule.evaluate(transaction)).isPresent();
    }

    @Test
    void fanOutCountsFromWindowStartRelativeToTransactionTime() {
        FanOutDetectionRule rule = new FanOutDetectionRule(thresholds, addressLists, transactionRepository);
        when(transactionRepository.countDistinctRecipientsFromAddress(anyString(), any())).thenReturn(5L);

        DetectionCommand command = rule.evaluate(transaction("0xsplitter", "0xr1", "1")).orElseThrow();

        verify(transactionRepository).countDistinctRecipientsFromAddress("0xsplitter", TX_TIME.minusSeconds(900));
        assertThat(command.evidence()).containsEntry("windowStart", "2026-06-01T11:45:00Z");
    }

    @Test
    void fanOutIsOffWhenRecipientThresholdIsOneOrLess() {
        FanOutDetectionRule rule = new FanOutDetectionRule(thresholds, addressLists, transactionRepository);
        when(transactionRepository.countDistinctRecipientsFromAddress(anyString(), any())).thenReturn(1_000L);

        for (int disabled : List.of(1, 0, -1)) {
            current = new DetectionThresholds(new BigDecimal("100.0"), new BigDecimal("50.0"), 3, 10, disabled, 15, 0);
            assertThat(rule.evaluate(transaction("0xsplitter", "0xr1", "1"))).isEmpty();
        }
        verifyNoInteractions(transactionRepository);
    }

    @Test
    void fanOutExcludesOwnExchangeWalletWithoutQuerying() {
        FanOutDetectionRule fanOut = new FanOutDetectionRule(thresholds, addressLists, transactionRepository);
        RapidTransferDetectionRule rapid =
                new RapidTransferDetectionRule(thresholds, addressLists, transactionRepository);
        Transaction fromOwnWallet = transaction(EXCHANGE, "0xcustomer", "1");

        assertThat(fanOut.evaluate(fromOwnWallet)).isEmpty();
        assertThat(rapid.evaluate(fromOwnWallet)).isEmpty();
        verifyNoInteractions(transactionRepository);
    }

    @Test
    void paymentsIntoOwnExchangeWalletStillCountForTheSender() {
        // 제외 대상은 "보내는 쪽이 자사 지갑"일 때뿐이다
        FanOutDetectionRule rule = new FanOutDetectionRule(thresholds, addressLists, transactionRepository);
        when(transactionRepository.countDistinctRecipientsFromAddress(anyString(), any())).thenReturn(5L);

        assertThat(rule.evaluate(transaction("0xsplitter", EXCHANGE, "1"))).isPresent();
    }

    // ---- WHALE_ACTIVITY (관심 주소) ----

    @Test
    void watchlistMatchesRecipientAndRecordsDirection() {
        WatchlistActivityDetectionRule rule = new WatchlistActivityDetectionRule(addressLists);

        DetectionCommand command = rule.evaluate(transaction("0xother", WATCHED, "0")).orElseThrow();

        assertThat(command.eventType()).isEqualTo(EventType.WHALE_ACTIVITY);
        assertThat(command.riskScore()).isEqualTo(90);
        assertThat(command.walletAddress()).isEqualTo(WATCHED);
        assertThat(command.evidence()).containsEntry("matchedDirection", "TO");
        assertThat(command.evidence()).containsEntry("counterpartyAddress", "0xother");
    }

    @Test
    void watchlistPrefersSenderWhenBothSidesAreWatched() {
        lists = new DetectionAddressLists(List.of(WATCHED, "0xwatched2"), List.of());
        WatchlistActivityDetectionRule rule = new WatchlistActivityDetectionRule(addressLists);
        Transaction transaction = transaction("0xwatched2", WATCHED, "1");

        DetectionCommand command = rule.evaluate(transaction).orElseThrow();

        assertThat(command.walletAddress()).isEqualTo("0xwatched2");
        assertThat(command.evidence()).containsEntry("matchedDirection", "FROM");
        // cooldown을 거는 지갑과 이벤트에 적는 지갑이 같아야 억제가 맞게 동작한다
        assertThat(rule.cooldownWalletAddress(transaction)).isEqualTo(command.walletAddress());
    }

    @Test
    void watchlistMatchesCaseInsensitivelyAndKeepsOriginalSpelling() {
        WatchlistActivityDetectionRule rule = new WatchlistActivityDetectionRule(addressLists);

        DetectionCommand command = rule.evaluate(transaction("0xWatched", "0xother", "1")).orElseThrow();

        assertThat(command.walletAddress()).isEqualTo("0xWatched");
        assertThat(command.evidence()).containsEntry("matchedDirection", "FROM");
    }

    @Test
    void watchlistStaysQuietWithoutMatchAndAppliesNoCooldown() {
        WatchlistActivityDetectionRule rule = new WatchlistActivityDetectionRule(addressLists);
        Transaction transaction = transaction("0xother", "0xsomeone", "1000000");

        assertThat(rule.evaluate(transaction)).isEmpty();
        assertThat(rule.cooldownWalletAddress(transaction)).isNull();
    }

    @Test
    void watchlistIsOffWhenListIsEmptyOrMissing() {
        WatchlistActivityDetectionRule rule = new WatchlistActivityDetectionRule(addressLists);

        lists = new DetectionAddressLists(List.of(), List.of(EXCHANGE));
        assertThat(rule.evaluate(transaction(WATCHED, "0xother", "1"))).isEmpty();

        lists = new DetectionAddressLists(null, List.of(EXCHANGE));
        assertThat(rule.evaluate(transaction(WATCHED, "0xother", "1"))).isEmpty();
    }

    @Test
    void watchlistHandlesContractCreationByWatchedSender() {
        WatchlistActivityDetectionRule rule = new WatchlistActivityDetectionRule(addressLists);

        DetectionCommand command = rule.evaluate(transaction(WATCHED, CONTRACT_CREATION, "0")).orElseThrow();

        assertThat(command.evidence()).containsEntry("matchedDirection", "FROM");
        assertThat(command.evidence()).containsEntry("counterpartyAddress", CONTRACT_CREATION);
    }
}
