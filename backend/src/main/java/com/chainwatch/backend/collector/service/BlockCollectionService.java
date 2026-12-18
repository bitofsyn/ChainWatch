package com.chainwatch.backend.collector.service;

import com.chainwatch.backend.collector.api.CollectorResponse;
import com.chainwatch.backend.collector.client.BlockchainClient;
import com.chainwatch.backend.collector.config.CollectorProperties;
import com.chainwatch.backend.collector.domain.CollectorState;
import com.chainwatch.backend.collector.dto.BlockDto;
import com.chainwatch.backend.collector.kafka.RawEventPublisher;
import com.chainwatch.backend.collector.metrics.CollectorMetrics;
import com.chainwatch.backend.collector.repository.CollectorStateRepository;
import com.chainwatch.backend.detection.config.DetectionProperties;
import com.chainwatch.backend.transaction.domain.Transaction;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 블록 수집 오케스트레이션: 다음 수집 대상 결정 → 블록 조회 → 저장/탐지 → Kafka 발행.
 * 폴링 스케줄러, WebSocket 구독자, 수동 API가 공통으로 사용한다.
 */
@Service
public class BlockCollectionService {

    private static final Logger log = LoggerFactory.getLogger(BlockCollectionService.class);

    private final BlockchainClient blockchainClient;
    private final CollectorProperties collectorProperties;
    private final CollectorStateRepository collectorStateRepository;
    private final CollectedBlockProcessor blockProcessor;
    private final RawEventPublisher rawEventPublisher;
    private final CollectorMetrics metrics;
    /** true면 탐지를 raw-transactions 소비자가 맡는다. 이때 발행 누락은 곧 탐지 누락이다. */
    private final boolean detectionOverKafka;

    /** 폴링·WebSocket·수동 트리거가 겹칠 때 catch-up 루프의 중복 실행을 막는다. */
    private final AtomicBoolean collecting = new AtomicBoolean(false);

    @Autowired
    public BlockCollectionService(
            BlockchainClient blockchainClient,
            CollectorProperties collectorProperties,
            CollectorStateRepository collectorStateRepository,
            CollectedBlockProcessor blockProcessor,
            RawEventPublisher rawEventPublisher,
            CollectorMetrics metrics,
            DetectionProperties detectionProperties
    ) {
        this(blockchainClient, collectorProperties, collectorStateRepository, blockProcessor,
                rawEventPublisher, metrics, detectionProperties.isKafkaMode());
    }

    BlockCollectionService(
            BlockchainClient blockchainClient,
            CollectorProperties collectorProperties,
            CollectorStateRepository collectorStateRepository,
            CollectedBlockProcessor blockProcessor,
            RawEventPublisher rawEventPublisher,
            CollectorMetrics metrics,
            boolean detectionOverKafka
    ) {
        this.detectionOverKafka = detectionOverKafka;
        this.blockchainClient = blockchainClient;
        this.collectorProperties = collectorProperties;
        this.collectorStateRepository = collectorStateRepository;
        this.blockProcessor = blockProcessor;
        this.rawEventPublisher = rawEventPublisher;
        this.metrics = metrics;
    }

    /**
     * 마지막 수집 지점 다음 블록부터 체인 최신 블록까지 수집한다 (배치 상한 적용).
     *
     * @return 이번 호출에서 수집한 블록 수
     */
    public int collectUpToLatest() {
        return collectUpToLatest(() -> true);
    }

    /**
     * {@link #collectUpToLatest()}와 같지만 블록 하나를 처리할 때마다 {@code keepGoing}을 확인한다.
     * 관리자가 자동 수집을 끄면 진행 중이던 catch-up 주기도 다음 블록에서 멈춘다 — 느린 환경에서는
     * 한 주기(max-blocks-per-poll)가 수 분씩 걸려, 끈 뒤에도 수집이 한참 이어졌다.
     */
    public int collectUpToLatest(BooleanSupplier keepGoing) {
        return collectUpTo(blockchainClient.fetchLatestBlockNumber(), keepGoing);
    }

    /**
     * 마지막 수집 지점 다음 블록부터 {@code targetBlockNumber}까지 순서대로 수집한다.
     * 재시작 후에도 저장된 상태에서 이어서 수집하므로 중복·누락이 없다.
     */
    public int collectUpTo(long targetBlockNumber) {
        return collectUpTo(targetBlockNumber, () -> true);
    }

    /** {@code keepGoing}이 false가 되면 이미 처리한 블록까지만 저장하고 주기를 끝낸다. */
    public int collectUpTo(long targetBlockNumber, BooleanSupplier keepGoing) {
        if (!collecting.compareAndSet(false, true)) {
            log.debug("Collection already in progress, skipping trigger up to block {}", targetBlockNumber);
            return 0;
        }
        try {
            recordObservedChainHead(targetBlockNumber);
            long next = skipStaleBacklog(nextBlockNumber(targetBlockNumber), targetBlockNumber);
            String expectedParentHash = expectedParentHashFor(next);
            int processed = 0;
            while (next <= targetBlockNumber && processed < collectorProperties.maxBlocksPerPoll()) {
                if (processed > 0 && !keepGoing.getAsBoolean()) {
                    log.info("Collection stopped by operator after {} block(s) (next={})", processed, next);
                    return processed;
                }
                BlockDto block = blockchainClient.fetchBlock(next);
                if (isReorged(expectedParentHash, block)) {
                    rewindAfterReorg(block, expectedParentHash);
                    return processed;
                }
                processFetchedBlock(block);
                expectedParentHash = block.blockHash();
                next++;
                processed++;
            }
            if (next <= targetBlockNumber) {
                log.info("Collector is catching up: {} blocks remaining (next={}, head={})",
                        targetBlockNumber - next + 1, next, targetBlockNumber);
            }
            return processed;
        } finally {
            collecting.set(false);
        }
    }

    public CollectorResponse collectLatestBlock() {
        return collectSingleBlock(blockchainClient.fetchLatestBlockNumber());
    }

    public CollectorResponse collectBlock(long blockNumber) {
        return collectSingleBlock(blockNumber);
    }

    public long lastCollectedBlockNumber() {
        return collectorStateRepository.findById(CollectedBlockProcessor.COLLECTOR_NAME)
                .map(CollectorState::getLastCollectedBlock)
                .orElse(-1L);
    }

    /**
     * 체인 head 관측치를 상태에 기록한다(단조 증가). confirmations 계산의 기준값이 된다.
     * collectUpTo의 target은 폴러(fetchLatestBlockNumber)든 WebSocket(신규 head 블록)이든 항상 체인 head다.
     * 상태 행이 아직 없으면(최초 기동) 이번 사이클의 블록 처리로 행이 생기고 다음 사이클부터 기록된다.
     */
    private void recordObservedChainHead(long chainHead) {
        collectorStateRepository.findById(CollectedBlockProcessor.COLLECTOR_NAME)
                .ifPresent(state -> {
                    if (state.observeChainHead(chainHead)) {
                        collectorStateRepository.save(state);
                    }
                });
    }

    /** 직전 수집 블록의 해시. 다음 블록의 parentHash와 일치해야 정상 체인이다. */
    private String expectedParentHashFor(long nextBlockNumber) {
        return collectorStateRepository.findById(CollectedBlockProcessor.COLLECTOR_NAME)
                .filter(state -> state.getLastCollectedBlock() == nextBlockNumber - 1)
                .map(CollectorState::getLastCollectedBlockHash)
                .orElse(null);
    }

    private boolean isReorged(String expectedParentHash, BlockDto block) {
        return expectedParentHash != null && !expectedParentHash.equals(block.parentHash());
    }

    /**
     * reorg 감지 시 설정된 깊이만큼 되감아 다음 사이클에 정규 체인을 다시 수집한다.
     * 트랜잭션은 txHash로 dedupe되므로 재수집이 안전하다(고아 트랜잭션 정리는 추후 과제).
     */
    private void rewindAfterReorg(BlockDto block, String expectedParentHash) {
        long rewindTo = Math.max(0, block.blockNumber() - 1 - collectorProperties.reorgRewindDepth());
        metrics.incrementReorg();
        log.warn("[REORG] Chain reorganization detected at block {}: expected parent {} but got {}. "
                        + "Rewinding to block {} (depth={})",
                block.blockNumber(), expectedParentHash, block.parentHash(),
                rewindTo, collectorProperties.reorgRewindDepth());
        collectorStateRepository.findById(CollectedBlockProcessor.COLLECTOR_NAME)
                .ifPresent(state -> {
                    state.rewindTo(rewindTo);
                    collectorStateRepository.save(state);
                });
    }

    private CollectorResponse collectSingleBlock(long blockNumber) {
        BlockDto block = blockchainClient.fetchBlock(blockNumber);
        return processFetchedBlock(block);
    }

    private CollectorResponse processFetchedBlock(BlockDto block) {
        log.info("[BLOCK_RECEIVED] number={} hash={} transactions={}",
                block.blockNumber(), block.blockHash(), block.transactionCount());

        if (detectionOverKafka) {
            // 수집 위치를 올리기 전에 발행을 확정한다. 실패하면 예외로 이 블록이 중단되고 다음 주기에 다시 수집된다.
            // 저장 뒤에 발행하면 발행만 실패한 블록의 트랜잭션이 탐지 없이 넘어간다.
            rawEventPublisher.publishBlockOrThrow(block);
        }

        List<Transaction> savedTransactions = blockProcessor.process(block);
        log.info("[TRANSACTION_PARSED] block={} parsed={} saved={}",
                block.blockNumber(), block.transactionCount(), savedTransactions.size());

        if (!detectionOverKafka) {
            rawEventPublisher.publishBlock(block);
        }
        metrics.recordBlockCollected(block.transactionCount());

        return new CollectorResponse(
                block.blockNumber(),
                block.transactionCount(),
                savedTransactions.size(),
                block.network(),
                collectorProperties.provider().name()
        );
    }

    /**
     * 처리 속도가 체인보다 느린 환경(무료 호스팅 등)에서는 catch-up이 끝나지 않고 지연만 계속 커진다.
     * 지연이 max-lag-blocks를 넘으면 밀린 구간은 수집·탐지하지 않고 최신 블록부터 다시 시작해
     * 관제 화면이 오래된 데이터에 묶이지 않게 한다. 건너뛴 구간은 경고 로그로 남긴다.
     * 다음 블록의 parentHash 비교는 직전 블록이 아니므로 자연히 생략된다.
     */
    private long skipStaleBacklog(long next, long chainHead) {
        long maxLag = collectorProperties.maxLagBlocks();
        long lag = chainHead - next + 1;
        if (maxLag <= 0 || lag <= maxLag) {
            return next;
        }
        metrics.recordBlocksSkipped(chainHead - next);
        log.warn("[COLLECTOR_SKIP] Collector is {} blocks behind (limit {}). Skipping blocks {}..{} "
                        + "and resuming from chain head {}",
                lag, maxLag, next, chainHead - 1, chainHead);
        return chainHead;
    }

    private long nextBlockNumber(long chainHead) {
        return collectorStateRepository.findById(CollectedBlockProcessor.COLLECTOR_NAME)
                .map(state -> state.getLastCollectedBlock() + 1)
                .orElseGet(() -> collectorProperties.startBlock() > 0
                        ? collectorProperties.startBlock()
                        : chainHead);
    }
}
