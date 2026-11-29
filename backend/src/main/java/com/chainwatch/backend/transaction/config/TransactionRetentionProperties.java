package com.chainwatch.backend.transaction.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 수집한 거래의 보관 정책.
 * 거래는 블록마다 수백 건씩 쌓이므로 용량이 작은 DB(무료 1GB 등)는 금방 찬다. 오래된 거래를
 * 주기적으로 지우되, 탐지 이벤트가 참조하는 거래는 조사 근거이므로 절대 지우지 않는다.
 * 기간(maxAgeDays)과 건수(maxRows) 중 하나라도 넘으면 정리 대상이다.
 */
@ConfigurationProperties(prefix = "chainwatch.transactions.retention")
public record TransactionRetentionProperties(
        boolean enabled,
        /** 수집한 지 이 일수가 지난 거래를 정리한다. 0 이하면 기간으로는 정리하지 않는다. */
        long maxAgeDays,
        /** 가장 최근 거래 이 건수만 남기고 그보다 앞선 거래를 정리한다. 0 이하면 건수로는 정리하지 않는다. */
        long maxRows,
        /** 한 번의 삭제 쿼리로 지울 건수. 잠금 시간을 짧게 유지한다. */
        int batchSize,
        /** 한 주기에 실행할 삭제 쿼리 횟수 상한. */
        int maxBatchesPerRun
) {

    public TransactionRetentionProperties {
        if (batchSize <= 0) {
            batchSize = 1000;
        }
        if (maxBatchesPerRun <= 0) {
            maxBatchesPerRun = 10;
        }
    }
}
