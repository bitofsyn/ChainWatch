package com.chainwatch.backend.transaction.repository;

import com.chainwatch.backend.transaction.domain.Transaction;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TransactionRepository
        extends JpaRepository<Transaction, Long>, JpaSpecificationExecutor<Transaction>, TransactionSliceRepository {

    Optional<Transaction> findByTxHash(String txHash);

    List<Transaction> findByTxHashIn(Collection<String> txHashes);

    long countByTimestampAfter(Instant threshold);

    /** 가장 최근에 수집한 거래의 id. 거래가 없으면 null. */
    @Query("select max(t.id) from Transaction t")
    Long findMaxId();

    /**
     * 보관 정리 대상 id를 오래된 순으로 고른다: 수집 시각이 {@code ageCutoff} 이전이거나
     * id가 {@code idCutoff} 이하이면서, 탐지 이벤트가 참조하지 않는 거래.
     * 수집 시각이 없는 예전 행은 블록 시각으로 판단한다.
     */
    @Query("""
            select t.id
            from Transaction t
            where (t.collectedAt < :ageCutoff
                   or (t.collectedAt is null and t.timestamp < :ageCutoff)
                   or t.id <= :idCutoff)
              and not exists (select 1 from DetectionEvent e where e.transaction = t)
            order by t.id
            """)
    List<Long> findExpiredUnreferencedIds(
            @Param("ageCutoff") Instant ageCutoff,
            @Param("idCutoff") long idCutoff,
            Pageable pageable
    );

    /**
     * 반열림 구간 [from, to)에 수집(저장)한 건수. KPI 창 비교(현재 5분 vs 직전 5분)에 사용한다.
     * 블록 시각이 아니라 수집 시각 기준이다 — 수집이 체인보다 몇 분 늦으면 블록 시각 기준으로는
     * 최근 5분이 0건으로 보여, 탐지는 계속되는데 처리량만 0으로 표시됐다.
     */
    @Query("select count(t) from Transaction t where t.collectedAt >= :from and t.collectedAt < :to")
    long countCollectedInWindow(@Param("from") Instant from, @Param("to") Instant to);

    /**
     * 수집 시각의 시간 버킷별 수집 건수를 DB에서 집계한다(행 로드 없이 group by).
     * 수집 시각이 없는 예전 행은 블록 시각으로 대신한다.
     * epoch 초를 버킷 크기로 내림해 그룹핑하며 H2(PostgreSQL 모드)/PostgreSQL 모두 동작한다.
     * 결과 행: [bucketEpochSeconds(Number), count(Number)]
     */
    @Query(value = """
            select cast(floor(extract(epoch from coalesce(t.collected_at, t.timestamp)) / :bucketSeconds) as bigint)
                       * :bucketSeconds as bucket_epoch,
                   count(*) as cnt
            from transactions t
            where t.collected_at >= :since
               or (t.collected_at is null and t.timestamp >= :since)
            group by bucket_epoch
            order by bucket_epoch
            """, nativeQuery = true)
    List<Object[]> countCollectedByTimeBucketSince(
            @Param("since") Instant since,
            @Param("bucketSeconds") long bucketSeconds
    );


    @Query("""
            select count(t)
            from Transaction t
            where lower(t.fromAddress) = lower(:fromAddress)
              and t.timestamp >= :thresholdTime
            """)
    long countRecentTransfersFromAddress(
            @Param("fromAddress") String fromAddress,
            @Param("thresholdTime") Instant thresholdTime
    );

    /**
     * 특정 발신 지갑이 최근 시간창 동안 자금을 보낸 서로 다른 수신 주소의 수(out-degree).
     * 자금 분산(peeling chain/스플리팅) 그래프 패턴 탐지에 사용한다.
     * 컨트랙트 생성 등 수신자 미상 트랜잭션은 집계에서 제외한다.
     */
    @Query("""
            select count(distinct lower(t.toAddress))
            from Transaction t
            where lower(t.fromAddress) = lower(:fromAddress)
              and t.timestamp >= :thresholdTime
              and t.toAddress is not null
              and t.toAddress <> 'CONTRACT_CREATION'
            """)
    long countDistinctRecipientsFromAddress(
            @Param("fromAddress") String fromAddress,
            @Param("thresholdTime") Instant thresholdTime
    );

    default Page<Transaction> search(
            String wallet,
            Long blockNumber,
            Instant from,
            Instant to,
            Pageable pageable
    ) {
        return findAll(TransactionSpecifications.search(wallet, blockNumber, from, to), pageable);
    }

    // ── 지갑 거래 상대 집계(조사 패널) ─────────────

    /** 이 지갑이 보낸 상대 주소별 [주소, 건수, 금액 합계, 마지막 거래 시각], 건수 많은 순 */
    @Query("""
            select t.toAddress, count(t), sum(t.amount), max(t.timestamp)
            from Transaction t
            where t.fromAddress = :address and t.toAddress is not null
            group by t.toAddress
            order by count(t) desc, sum(t.amount) desc
            """)
    List<Object[]> summarizeRecipients(@Param("address") String address, org.springframework.data.domain.Pageable pageable);

    /** 이 지갑이 받은 상대 주소별 [주소, 건수, 금액 합계, 마지막 거래 시각], 건수 많은 순 */
    @Query("""
            select t.fromAddress, count(t), sum(t.amount), max(t.timestamp)
            from Transaction t
            where t.toAddress = :address
            group by t.fromAddress
            order by count(t) desc, sum(t.amount) desc
            """)
    List<Object[]> summarizeSenders(@Param("address") String address, org.springframework.data.domain.Pageable pageable);

    long countByFromAddress(String fromAddress);

    long countByToAddress(String toAddress);
}
