package com.chainwatch.backend.transaction.service;

import com.chainwatch.backend.transaction.config.TransactionRetentionProperties;
import com.chainwatch.backend.transaction.repository.TransactionRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 오래된 거래 정리 잡.
 *
 * <p>수집한 거래는 지우지 않으면 끝없이 늘어난다. 보관 기간이 지났거나 최근 N건 밖으로 밀려난
 * 거래를 작은 묶음으로 나눠 지운다. 탐지 이벤트가 참조하는 거래는 조사 근거이므로 남긴다
 * (조회 조건에서 제외하고, DB의 외래 키도 삭제를 막는다).
 *
 * <p>묶음마다 따로 커밋해 잠금을 짧게 유지하고, 한 주기의 묶음 수를 제한해 수집과 탐지를 방해하지 않는다.
 */
@Component
public class TransactionRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(TransactionRetentionJob.class);

    private final TransactionRetentionProperties properties;
    private final TransactionRepository transactionRepository;

    public TransactionRetentionJob(
            TransactionRetentionProperties properties,
            TransactionRepository transactionRepository
    ) {
        this.properties = properties;
        this.transactionRepository = transactionRepository;
    }

    @Scheduled(
            initialDelayString = "${chainwatch.transactions.retention.initial-delay-ms:120000}",
            fixedDelayString = "${chainwatch.transactions.retention.interval-ms:900000}"
    )
    public void purge() {
        if (!properties.enabled()) {
            return;
        }
        long deleted = purgeNow(Instant.now());
        if (deleted > 0) {
            log.info("[TX_RETENTION] deleted {} old transaction(s) (maxAgeDays={}, maxRows={})",
                    deleted, properties.maxAgeDays(), properties.maxRows());
        }
    }

    /** 스케줄과 분리된 실행 본체 (테스트에서 기준 시각을 주입해 호출). 지운 건수를 돌려준다. */
    public long purgeNow(Instant now) {
        // 기간 조건이 꺼져 있으면 어떤 행도 걸리지 않는 시각을 쓴다.
        Instant ageCutoff = properties.maxAgeDays() > 0
                ? now.minus(Duration.ofDays(properties.maxAgeDays()))
                : Instant.EPOCH;
        long idCutoff = rowCapIdCutoff();
        if (ageCutoff.equals(Instant.EPOCH) && idCutoff <= 0) {
            return 0;
        }

        long deleted = 0;
        for (int batch = 0; batch < properties.maxBatchesPerRun(); batch++) {
            List<Long> ids = transactionRepository.findExpiredUnreferencedIds(
                    ageCutoff, idCutoff, PageRequest.of(0, properties.batchSize()));
            if (ids.isEmpty()) {
                break;
            }
            transactionRepository.deleteAllByIdInBatch(ids);
            deleted += ids.size();
            if (ids.size() < properties.batchSize()) {
                break;
            }
        }
        return deleted;
    }

    /** 최근 maxRows건만 남기기 위한 id 경계. id는 수집 순서대로 증가하므로 이 값 이하가 정리 대상이다. */
    private long rowCapIdCutoff() {
        if (properties.maxRows() <= 0) {
            return 0;
        }
        Long maxId = transactionRepository.findMaxId();
        return maxId == null ? 0 : maxId - properties.maxRows();
    }
}
