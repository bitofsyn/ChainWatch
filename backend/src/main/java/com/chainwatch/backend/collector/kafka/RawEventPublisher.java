package com.chainwatch.backend.collector.kafka;

import com.chainwatch.backend.collector.dto.BlockDto;
import com.chainwatch.backend.collector.dto.TransactionDto;
import com.chainwatch.backend.collector.metrics.CollectorMetrics;
import com.chainwatch.backend.messaging.config.KafkaTopicProperties;
import com.chainwatch.backend.ops.config.InfraProperties;
import com.chainwatch.backend.collector.exception.CollectorException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * 수집된 블록/트랜잭션을 raw-blocks, raw-transactions 토픽으로 발행한다.
 * {@link #publishBlock}은 비동기이며 실패는 로그와 메트릭으로 기록한다(수집 파이프라인을 막지 않는다).
 * 탐지가 이 토픽에 달려 있는 구성(detection.mode=kafka)은 {@link #publishBlockOrThrow}로 브로커 확인까지 기다린다.
 */
@Component
public class RawEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(RawEventPublisher.class);

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final KafkaTopicProperties topics;
    private final CollectorMetrics metrics;
    /** false면 Kafka 미사용 구성: 발행을 건너뛴다(브로커 대기로 수집이 지연되지 않게). */
    private final boolean kafkaEnabled;

    @Autowired
    public RawEventPublisher(
            KafkaTemplate<String, Object> kafkaTemplate,
            KafkaTopicProperties topics,
            CollectorMetrics metrics,
            InfraProperties infraProperties
    ) {
        this(kafkaTemplate, topics, metrics, infraProperties.kafkaEnabled());
    }

    public RawEventPublisher(
            KafkaTemplate<String, Object> kafkaTemplate,
            KafkaTopicProperties topics,
            CollectorMetrics metrics
    ) {
        this(kafkaTemplate, topics, metrics, true);
    }

    private RawEventPublisher(
            KafkaTemplate<String, Object> kafkaTemplate,
            KafkaTopicProperties topics,
            CollectorMetrics metrics,
            boolean kafkaEnabled
    ) {
        this.kafkaTemplate = kafkaTemplate;
        this.topics = topics;
        this.metrics = metrics;
        this.kafkaEnabled = kafkaEnabled;
    }

    /** 브로커 확인을 기다리는 상한. 넘기면 블록을 실패로 보고 다음 주기에 다시 수집한다. */
    static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(15);

    public void publishBlock(BlockDto block) {
        if (!kafkaEnabled) {
            return;
        }
        try {
            send(block);
            log.info("[KAFKA_PUBLISH] block={} transactions={} topics=[{}, {}]",
                    block.blockNumber(), block.transactionCount(), topics.rawBlocks(), topics.rawTransactions());
        } catch (RuntimeException exception) {
            // 브로커 장애 시 send()가 동기로 실패할 수 있다(max.block.ms 대기 후).
            // 트랜잭션 수백 건에 대해 타임아웃을 반복하며 수집 루프를 세우지 않도록 즉시 중단한다.
            metrics.incrementError();
            log.error("[ERROR] Kafka publish aborted for block {}: {}", block.blockNumber(), exception.getMessage());
        }
    }

    /**
     * 블록의 모든 메시지가 브로커에 기록된 것을 확인하고 돌아온다. 하나라도 실패하면 예외를 던진다.
     * 탐지를 raw-transactions 소비자가 맡는 구성에서는 발행이 빠진 트랜잭션이 탐지 없이 지나가므로,
     * 호출자가 수집 위치를 올리기 전에 이 메서드로 발행을 확정해야 한다. 재발행은 소비자가 txHash로 걸러 안전하다.
     */
    public void publishBlockOrThrow(BlockDto block) {
        if (!kafkaEnabled) {
            return;
        }
        try {
            CompletableFuture.allOf(send(block).toArray(CompletableFuture[]::new))
                    .get(CONFIRM_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            log.info("[KAFKA_PUBLISH] block={} transactions={} topics=[{}, {}] confirmed",
                    block.blockNumber(), block.transactionCount(), topics.rawBlocks(), topics.rawTransactions());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw publishFailure(block, exception);
        } catch (ExecutionException | TimeoutException | RuntimeException exception) {
            metrics.incrementError();
            throw publishFailure(block, exception);
        }
    }

    private static CollectorException publishFailure(BlockDto block, Exception exception) {
        // 원인 메시지에는 브로커 주소가 섞일 수 있어 예외 종류만 남긴다(수동 수집 API 응답에 그대로 나간다).
        Throwable root = exception instanceof ExecutionException && exception.getCause() != null
                ? exception.getCause() : exception;
        return new CollectorException("Kafka publish was not confirmed for block " + block.blockNumber()
                + " (" + root.getClass().getSimpleName() + "); the block will be collected again");
    }

    private List<CompletableFuture<?>> send(BlockDto block) {
        Instant collectedAt = Instant.now();
        List<CompletableFuture<?>> sends = new ArrayList<>(block.transactions().size() + 1);
        RawBlockEvent blockEvent = RawBlockEvent.from(block, collectedAt);
        sends.add(kafkaTemplate.send(topics.rawBlocks(), String.valueOf(block.blockNumber()), blockEvent)
                .whenComplete((result, failure) -> {
                    if (failure != null) {
                        metrics.incrementError();
                        log.error("[ERROR] Failed to publish raw block {} to {}: {}",
                                block.blockNumber(), topics.rawBlocks(), failure.getMessage());
                    } else {
                        metrics.recordRawBlockPublished();
                    }
                }));

        for (TransactionDto transaction : block.transactions()) {
            RawTransactionEvent transactionEvent = RawTransactionEvent.from(transaction, collectedAt);
            sends.add(kafkaTemplate.send(topics.rawTransactions(), transaction.txHash(), transactionEvent)
                    .whenComplete((result, failure) -> {
                        if (failure != null) {
                            metrics.incrementError();
                            log.error("[ERROR] Failed to publish raw transaction {} to {}: {}",
                                    transaction.txHash(), topics.rawTransactions(), failure.getMessage());
                        } else {
                            metrics.recordRawTransactionsPublished(1);
                        }
                    }));
        }
        return sends;
    }
}
