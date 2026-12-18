package com.chainwatch.backend.collector.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chainwatch.backend.collector.api.CollectorResponse;
import com.chainwatch.backend.collector.client.BlockchainClient;
import com.chainwatch.backend.collector.config.CollectionMode;
import com.chainwatch.backend.collector.config.CollectorProperties;
import com.chainwatch.backend.collector.config.ProviderType;
import com.chainwatch.backend.collector.domain.CollectorState;
import com.chainwatch.backend.collector.dto.BlockDto;
import com.chainwatch.backend.collector.kafka.RawEventPublisher;
import com.chainwatch.backend.collector.metrics.CollectorMetrics;
import com.chainwatch.backend.collector.repository.CollectorStateRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class BlockCollectionServiceTest {

    private static final String NETWORK = "ethereum-mainnet";

    @Mock
    private BlockchainClient blockchainClient;

    @Mock
    private CollectorStateRepository collectorStateRepository;

    @Mock
    private CollectedBlockProcessor blockProcessor;

    @Mock
    private RawEventPublisher rawEventPublisher;

    private BlockCollectionService service;

    @BeforeEach
    void setUp() {
        CollectorProperties properties = new CollectorProperties(
                ProviderType.RPC, CollectionMode.POLLING, true,
                15_000, 0, 5, 6, 12, null, null, null, 0);
        service = new BlockCollectionService(
                blockchainClient, properties, collectorStateRepository,
                blockProcessor, rawEventPublisher,
                new CollectorMetrics(new SimpleMeterRegistry()), false);
    }

    @Test
    void startsFromChainHeadWhenNoStateAndNoStartBlock() {
        when(blockchainClient.fetchLatestBlockNumber()).thenReturn(200L);
        when(collectorStateRepository.findById(any())).thenReturn(Optional.empty());
        when(blockchainClient.fetchBlock(200L)).thenReturn(block(200));
        when(blockProcessor.process(any())).thenReturn(List.of());

        int collected = service.collectUpToLatest();

        assertThat(collected).isEqualTo(1);
        verify(blockchainClient).fetchBlock(200L);
        verify(rawEventPublisher).publishBlock(any(BlockDto.class));
    }

    /** 자동 수집을 끄면 진행 중인 주기도 다음 블록에서 멈추고, 이미 처리한 블록은 유지한다. */
    @Test
    void stopsCatchUpAtNextBlockWhenOperatorDisablesCollection() {
        when(blockchainClient.fetchLatestBlockNumber()).thenReturn(14L);
        when(collectorStateRepository.findById(any()))
                .thenReturn(Optional.of(new CollectorState("ethereum-main-collector", 9L, Instant.now())));
        when(blockchainClient.fetchBlock(anyLong())).thenAnswer(invocation -> block(invocation.getArgument(0)));
        when(blockProcessor.process(any())).thenReturn(List.of());
        java.util.concurrent.atomic.AtomicInteger checks = new java.util.concurrent.atomic.AtomicInteger();

        // 두 번째 블록까지는 켜져 있다가 그 뒤에 꺼진 상황
        int collected = service.collectUpToLatest(() -> checks.incrementAndGet() < 2);

        assertThat(collected).isEqualTo(2);
        verify(blockchainClient).fetchBlock(10L);
        verify(blockchainClient).fetchBlock(11L);
        verify(blockchainClient, org.mockito.Mockito.never()).fetchBlock(12L);
    }

    @Test
    void resumesFromLastCollectedBlockAfterRestart() {
        when(blockchainClient.fetchLatestBlockNumber()).thenReturn(12L);
        when(collectorStateRepository.findById(any()))
                .thenReturn(Optional.of(new CollectorState("ethereum-main-collector", 9L, Instant.now())));
        when(blockchainClient.fetchBlock(anyLong())).thenAnswer(invocation -> block(invocation.getArgument(0)));
        when(blockProcessor.process(any())).thenReturn(List.of());

        int collected = service.collectUpToLatest();

        assertThat(collected).isEqualTo(3);
        verify(blockchainClient).fetchBlock(10L);
        verify(blockchainClient).fetchBlock(11L);
        verify(blockchainClient).fetchBlock(12L);
        verify(rawEventPublisher, times(3)).publishBlock(any(BlockDto.class));
    }

    @Test
    void limitsCatchUpBatchToMaxBlocksPerPoll() {
        when(blockchainClient.fetchLatestBlockNumber()).thenReturn(100L);
        when(collectorStateRepository.findById(any()))
                .thenReturn(Optional.of(new CollectorState("ethereum-main-collector", 0L, Instant.now())));
        when(blockchainClient.fetchBlock(anyLong())).thenAnswer(invocation -> block(invocation.getArgument(0)));
        when(blockProcessor.process(any())).thenReturn(List.of());

        int collected = service.collectUpToLatest();

        assertThat(collected).isEqualTo(5);
        verify(blockchainClient).fetchBlock(1L);
        verify(blockchainClient).fetchBlock(5L);
        verify(blockchainClient, never()).fetchBlock(6L);
    }

    /** 지연이 상한을 넘으면 밀린 구간을 건너뛰고 체인 최신 블록부터 수집한다. */
    @Test
    void jumpsToChainHeadWhenLagExceedsLimit() {
        BlockCollectionService skipping = serviceWithMaxLag(100);
        when(blockchainClient.fetchLatestBlockNumber()).thenReturn(1_000L);
        when(collectorStateRepository.findById(any()))
                .thenReturn(Optional.of(new CollectorState("ethereum-main-collector", 500L, Instant.now())));
        when(blockchainClient.fetchBlock(1_000L)).thenReturn(block(1_000));
        when(blockProcessor.process(any())).thenReturn(List.of());

        int collected = skipping.collectUpToLatest();

        assertThat(collected).isEqualTo(1);
        verify(blockchainClient).fetchBlock(1_000L);
        verify(blockchainClient, never()).fetchBlock(501L);
    }

    /** 지연이 상한 이내면 기존처럼 밀린 블록부터 순서대로 따라잡는다. */
    @Test
    void keepsCatchingUpWhenLagWithinLimit() {
        BlockCollectionService skipping = serviceWithMaxLag(100);
        when(blockchainClient.fetchLatestBlockNumber()).thenReturn(550L);
        when(collectorStateRepository.findById(any()))
                .thenReturn(Optional.of(new CollectorState("ethereum-main-collector", 500L, Instant.now())));
        when(blockchainClient.fetchBlock(anyLong())).thenAnswer(invocation -> block(invocation.getArgument(0)));
        when(blockProcessor.process(any())).thenReturn(List.of());

        skipping.collectUpToLatest();

        verify(blockchainClient).fetchBlock(501L);
        verify(blockchainClient, never()).fetchBlock(550L);
    }

    private BlockCollectionService kafkaDetectionService() {
        CollectorProperties properties = new CollectorProperties(
                ProviderType.RPC, CollectionMode.POLLING, true,
                15_000, 0, 5, 6, 12, null, null, null, 0);
        return new BlockCollectionService(
                blockchainClient, properties, collectorStateRepository,
                blockProcessor, rawEventPublisher,
                new CollectorMetrics(new SimpleMeterRegistry()), true);
    }

    @Test
    void kafkaDetectionConfirmsPublishBeforeStoringTheBlock() {
        when(blockchainClient.fetchBlock(42L)).thenReturn(block(42));
        when(blockProcessor.process(any())).thenReturn(List.of());

        kafkaDetectionService().collectBlock(42L);

        var order = inOrder(rawEventPublisher, blockProcessor);
        order.verify(rawEventPublisher).publishBlockOrThrow(any(BlockDto.class));
        order.verify(blockProcessor).process(any(BlockDto.class));
        verify(rawEventPublisher, never()).publishBlock(any());
    }

    @Test
    void kafkaDetectionLeavesTheBlockUncollectedWhenPublishFails() {
        when(blockchainClient.fetchBlock(42L)).thenReturn(block(42));
        doThrow(new com.chainwatch.backend.collector.exception.CollectorException("not confirmed"))
                .when(rawEventPublisher).publishBlockOrThrow(any());

        assertThatThrownBy(() -> kafkaDetectionService().collectBlock(42L))
                .isInstanceOf(com.chainwatch.backend.collector.exception.CollectorException.class);

        // 저장·상태 전진이 없어야 다음 주기가 같은 블록을 다시 수집한다.
        verify(blockProcessor, never()).process(any());
    }

    private BlockCollectionService serviceWithMaxLag(long maxLagBlocks) {
        CollectorProperties properties = new CollectorProperties(
                ProviderType.RPC, CollectionMode.POLLING, true,
                15_000, 0, 5, 6, 12, null, null, null, maxLagBlocks);
        return new BlockCollectionService(
                blockchainClient, properties, collectorStateRepository,
                blockProcessor, rawEventPublisher,
                new CollectorMetrics(new SimpleMeterRegistry()), false);
    }

    @Test
    void skipsWhenTargetAlreadyCollected() {
        when(collectorStateRepository.findById(any()))
                .thenReturn(Optional.of(new CollectorState("ethereum-main-collector", 50L, Instant.now())));

        int collected = service.collectUpTo(50L);

        assertThat(collected).isZero();
        verify(blockchainClient, never()).fetchBlock(anyLong());
    }

    @Test
    void manualSingleBlockCollectionReturnsResponse() {
        when(blockchainClient.fetchBlock(42L)).thenReturn(block(42));
        when(blockProcessor.process(any())).thenReturn(List.of());

        CollectorResponse response = service.collectBlock(42L);

        assertThat(response.blockNumber()).isEqualTo(42L);
        assertThat(response.network()).isEqualTo(NETWORK);
        assertThat(response.provider()).isEqualTo("RPC");
        verify(rawEventPublisher).publishBlock(any(BlockDto.class));
    }

    @Test
    void rewindsStateWhenReorgDetected() {
        CollectorState state = new CollectorState("ethereum-main-collector", 99L, Instant.now());
        state.updateLastCollectedBlock(99L, "0xcanonical99");
        when(collectorStateRepository.findById(any())).thenReturn(Optional.of(state));
        BlockDto reorgedBlock = new BlockDto(100L, "0xhash100", "0xuncle99", Instant.EPOCH, "0xminer",
                BigInteger.ZERO, BigInteger.ZERO, NETWORK, List.of());
        when(blockchainClient.fetchBlock(100L)).thenReturn(reorgedBlock);

        int collected = service.collectUpTo(101L);

        assertThat(collected).isZero();
        assertThat(state.getLastCollectedBlock()).isEqualTo(93L); // 100 - 1 - rewindDepth(6)
        verify(collectorStateRepository, atLeastOnce()).save(state);
        verify(blockProcessor, never()).process(any());
        verify(blockchainClient, never()).fetchBlock(101L);
    }

    @Test
    void recordsObservedChainHeadWhenCollecting() {
        CollectorState state = new CollectorState("ethereum-main-collector", 9L, Instant.now());
        state.updateLastCollectedBlock(9L, "0xhash9");
        when(blockchainClient.fetchLatestBlockNumber()).thenReturn(12L);
        when(collectorStateRepository.findById(any())).thenReturn(Optional.of(state));
        when(blockchainClient.fetchBlock(anyLong())).thenAnswer(invocation -> block(invocation.getArgument(0)));
        when(blockProcessor.process(any())).thenReturn(List.of());

        service.collectUpToLatest();

        assertThat(state.getLastKnownChainHead()).isEqualTo(12L);
        verify(collectorStateRepository).save(state);
    }

    @Test
    void observedChainHeadNeverRegresses() {
        CollectorState state = new CollectorState("ethereum-main-collector", 95L, Instant.now());
        state.observeChainHead(100L);
        when(collectorStateRepository.findById(any())).thenReturn(Optional.of(state));

        service.collectUpTo(90L); // 이미 수집된 지점보다 낮은 target(지연 도착 head)

        assertThat(state.getLastKnownChainHead()).isEqualTo(100L);
    }

    @Test
    void reorgRewindKeepsObservedChainHead() {
        CollectorState state = new CollectorState("ethereum-main-collector", 99L, Instant.now());
        state.updateLastCollectedBlock(99L, "0xcanonical99");
        when(collectorStateRepository.findById(any())).thenReturn(Optional.of(state));
        BlockDto reorgedBlock = new BlockDto(100L, "0xhash100", "0xuncle99", Instant.EPOCH, "0xminer",
                BigInteger.ZERO, BigInteger.ZERO, NETWORK, List.of());
        when(blockchainClient.fetchBlock(100L)).thenReturn(reorgedBlock);

        service.collectUpTo(101L);

        // rewind는 수집 진행도만 되돌리고, head 관측치는 유지되어 rewind 구간이 "미확정"으로 판정된다.
        assertThat(state.getLastCollectedBlock()).isEqualTo(93L);
        assertThat(state.getLastKnownChainHead()).isEqualTo(101L);
    }

    /** parentHash가 직전 블록 해시와 연결되도록 생성해 연속성 검증을 통과시킨다. */
    private BlockDto block(long number) {
        return new BlockDto(number, "0xhash" + number, "0xhash" + (number - 1), Instant.EPOCH, "0xminer",
                BigInteger.ZERO, BigInteger.ZERO, NETWORK, List.of());
    }
}
