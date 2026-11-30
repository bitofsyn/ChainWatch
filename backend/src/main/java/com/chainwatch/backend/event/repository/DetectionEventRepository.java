package com.chainwatch.backend.event.repository;

import com.chainwatch.backend.event.domain.DetectionEvent;
import com.chainwatch.backend.event.domain.EventStatus;
import com.chainwatch.backend.event.domain.EventType;
import com.chainwatch.backend.event.domain.RiskLevel;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DetectionEventRepository
        extends JpaRepository<DetectionEvent, Long>, JpaSpecificationExecutor<DetectionEvent> {

    boolean existsByTransactionIdAndEventType(Long transactionId, EventType eventType);

    /**
     * 룰 cooldown 판정: 같은 지갑·같은 유형 이벤트가 기준 시각 이후 탐지되거나 다시 탐지됐는지 (DetectionService).
     * 재탐지를 기존 이벤트에 합치므로, 최초 탐지 시각만 보면 열린 이벤트가 있는 지갑을 매 거래 다시 평가하게 된다.
     */
    @Query("""
            select case when count(e) > 0 then true else false end
            from DetectionEvent e
            where e.walletAddress = :walletAddress
              and e.eventType = :eventType
              and (e.detectedAt > :threshold or e.lastDetectedAt > :threshold)
            """)
    boolean existsDetectedSince(
            @Param("walletAddress") String walletAddress,
            @Param("eventType") EventType eventType,
            @Param("threshold") Instant threshold);

    /**
     * 재탐지를 합칠 대표 이벤트 후보: 같은 지갑·같은 유형의 종결 전 이벤트를 먼저 탐지된 순으로 고른다.
     * 먼저 탐지된 이벤트를 대표로 삼아야 "언제부터 대기했는지"가 남는다. levels로 더 낮은 위험도의 이벤트에
     * 높은 위험도의 탐지가 묻히지 않게 한다.
     */
    @Query("""
            select e
            from DetectionEvent e
            where e.walletAddress = :walletAddress
              and e.eventType = :eventType
              and e.riskLevel in :levels
              and (e.status is null or e.status in (
                  com.chainwatch.backend.event.domain.EventStatus.NEW,
                  com.chainwatch.backend.event.domain.EventStatus.ACKNOWLEDGED,
                  com.chainwatch.backend.event.domain.EventStatus.INVESTIGATING))
            order by e.detectedAt asc, e.id asc
            """)
    List<DetectionEvent> findOpenByWalletAndTypeOldestFirst(
            @Param("walletAddress") String walletAddress,
            @Param("eventType") EventType eventType,
            @Param("levels") Collection<RiskLevel> levels,
            Pageable pageable);

    /**
     * 대표 이벤트로 합칠 HIGH 중복: 같은 지갑·같은 유형에 먼저 탐지된 종결 전 HIGH 이벤트가 있는 HIGH 미처리(NEW/레거시 null)
     * 이벤트. 사람이 맡은 이벤트(접수·조사 중)와 CRITICAL(제재 주소)은 대상이 아니다 (HighRiskDuplicateMergeJob).
     */
    @Query("""
            select e
            from DetectionEvent e
            where (e.status is null or e.status = com.chainwatch.backend.event.domain.EventStatus.NEW)
              and e.riskLevel = com.chainwatch.backend.event.domain.RiskLevel.HIGH
              and exists (
                  select 1
                  from DetectionEvent d
                  where d.walletAddress = e.walletAddress
                    and d.eventType = e.eventType
                    and d.riskLevel = com.chainwatch.backend.event.domain.RiskLevel.HIGH
                    and (d.status is null or d.status in (
                        com.chainwatch.backend.event.domain.EventStatus.NEW,
                        com.chainwatch.backend.event.domain.EventStatus.ACKNOWLEDGED,
                        com.chainwatch.backend.event.domain.EventStatus.INVESTIGATING))
                    and (d.detectedAt < e.detectedAt
                         or (d.detectedAt = e.detectedAt and d.id < e.id))
              )
            order by e.walletAddress, e.eventType, e.detectedAt, e.id
            """)
    List<DetectionEvent> findHighRiskDuplicatesToMerge();

    long countByDetectedAtAfter(Instant threshold);

    List<DetectionEvent> findTop6ByOrderByDetectedAtDesc();

    List<DetectionEvent> findTop6ByStatusInOrderByDetectedAtDesc(Collection<EventStatus> statuses);

    /** 자동 분석 대상 수: AI 리포트가 아직 없고 종결되지 않은 고위험 이벤트. */
    @Query("""
            select count(e)
            from DetectionEvent e
            where e.riskLevel in :levels
              and (e.status is null or e.status not in (
                  com.chainwatch.backend.event.domain.EventStatus.RESOLVED,
                  com.chainwatch.backend.event.domain.EventStatus.FALSE_POSITIVE))
              and not exists (select 1 from AiAnalysisReport r where r.detectionEvent = e)
            """)
    long countPendingAnalysis(@Param("levels") Collection<RiskLevel> levels);

    /**
     * 자동 분석 워커의 배치 선정: AI 리포트가 아직 없고 종결되지 않은 고위험 이벤트를
     * 위험 점수가 높은 순, 같은 점수면 최신순으로 고른다. 분석 속도가 탐지 속도보다 느린 환경에서
     * 오래된 순으로 고르면 워커가 지난 이벤트에만 묶여, 지금 검토 중인 이벤트에는 리포트가 붙지 않는다.
     */
    @Query("""
            select e
            from DetectionEvent e
            where e.riskLevel in :levels
              and (e.status is null or e.status not in (
                  com.chainwatch.backend.event.domain.EventStatus.RESOLVED,
                  com.chainwatch.backend.event.domain.EventStatus.FALSE_POSITIVE))
              and not exists (select 1 from AiAnalysisReport r where r.detectionEvent = e)
            order by e.riskScore desc, e.detectedAt desc
            """)
    List<DetectionEvent> findPendingAnalysisHighestRiskNewestFirst(
            @Param("levels") Collection<RiskLevel> levels,
            Pageable pageable
    );


    /** AI 분석 대기 중 가장 오래된 이벤트의 탐지 시각 */
    @Query("""
            select min(e.detectedAt)
            from DetectionEvent e
            where e.riskLevel in :levels
              and not exists (select 1 from AiAnalysisReport r where r.detectionEvent = e)
            """)
    Instant oldestPendingAnalysisDetectedAt(@Param("levels") Collection<RiskLevel> levels);

    /** 미처리(NEW/null) 이벤트 중 가장 오래된 탐지 시각 (Triage 팀 대기 큐) */
    @Query("""
            select min(e.detectedAt)
            from DetectionEvent e
            where e.status is null or e.status = com.chainwatch.backend.event.domain.EventStatus.NEW
            """)
    Instant oldestUnresolvedDetectedAt();

    /** 시간대별 추이 집계용. 버킷팅은 DB 방언 의존을 피해 애플리케이션에서 수행한다. */
    @Query("select e.detectedAt from DetectionEvent e where e.detectedAt >= :since")
    List<Instant> findDetectedAtSince(@Param("since") Instant since);

    /** 반열림 구간 [from, to) 탐지 건수. 탐지율 KPI(탐지/수집)의 분자에 사용한다. */
    @Query("select count(e) from DetectionEvent e where e.detectedAt >= :from and e.detectedAt < :to")
    long countDetectedInWindow(@Param("from") Instant from, @Param("to") Instant to);

    /**
     * 대응 backlog = CRITICAL/HIGH의 NEW(레거시 null 포함) + ACKNOWLEDGED.
     * MEDIUM/LOW는 자동 만료 대상이라 대응 대기 지표에서 제외한다(2026-07-19 재정의).
     * 정의는 ops overview와 통일한다.
     */
    @Query("""
            select count(e)
            from DetectionEvent e
            where (e.status is null
               or e.status = com.chainwatch.backend.event.domain.EventStatus.NEW
               or e.status = com.chainwatch.backend.event.domain.EventStatus.ACKNOWLEDGED)
              and e.riskLevel in (
                  com.chainwatch.backend.event.domain.RiskLevel.CRITICAL,
                  com.chainwatch.backend.event.domain.RiskLevel.HIGH)
            """)
    long countBacklog();

    /** backlog(CRITICAL/HIGH) 중 가장 오래 대기한 이벤트의 탐지 시각. backlog가 없으면 null. */
    @Query("""
            select min(e.detectedAt)
            from DetectionEvent e
            where (e.status is null
               or e.status = com.chainwatch.backend.event.domain.EventStatus.NEW
               or e.status = com.chainwatch.backend.event.domain.EventStatus.ACKNOWLEDGED)
              and e.riskLevel in (
                  com.chainwatch.backend.event.domain.RiskLevel.CRITICAL,
                  com.chainwatch.backend.event.domain.RiskLevel.HIGH)
            """)
    Instant oldestBacklogDetectedAt();

    /**
     * 저위험(MEDIUM/LOW) 미처리(NEW/null) 이벤트를 보존 기간 경과 시 일괄 자동 종결한다.
     * 데이터는 삭제하지 않고 RESOLVED + 사유로 남겨 통계·감사를 보존한다 (LowRiskBacklogExpiryJob).
     *
     * @return 종결 처리된 행 수
     */
    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true)
    @Query("""
            update DetectionEvent e
            set e.status = com.chainwatch.backend.event.domain.EventStatus.RESOLVED,
                e.resolutionReason = :reason,
                e.statusChangedAt = :now
            where (e.status is null or e.status = com.chainwatch.backend.event.domain.EventStatus.NEW)
              and e.riskLevel in (
                  com.chainwatch.backend.event.domain.RiskLevel.MEDIUM,
                  com.chainwatch.backend.event.domain.RiskLevel.LOW)
              and e.detectedAt < :cutoff
            """)
    int expireLowRiskBacklog(
            @Param("cutoff") Instant cutoff, @Param("reason") String reason, @Param("now") Instant now);

    /**
     * 저위험(MEDIUM/LOW) 미처리(NEW/null) 이벤트 중 같은 지갑·같은 유형의 더 최신 미처리
     * 이벤트가 존재하는 중복 발화 건을 일괄 자동 종결한다 — 지갑·유형당 최신 1건만 대응 큐에
     * 남긴다(만료 잡과 달리 보존 기간을 기다리지 않는다). 최신 이벤트가 이미 처리 중이거나
     * 종결된 경우는 대상이 아니다(살아있는 대표가 큐에 있을 때만 중복을 접는다).
     * 데이터는 삭제하지 않고 RESOLVED + 사유로 남긴다 (DuplicateEventTriageJob).
     *
     * @return 종결 처리된 행 수
     */
    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true)
    @Query("""
            update DetectionEvent e
            set e.status = com.chainwatch.backend.event.domain.EventStatus.RESOLVED,
                e.resolutionReason = :reason,
                e.statusChangedAt = :now
            where (e.status is null or e.status = com.chainwatch.backend.event.domain.EventStatus.NEW)
              and e.riskLevel in (
                  com.chainwatch.backend.event.domain.RiskLevel.MEDIUM,
                  com.chainwatch.backend.event.domain.RiskLevel.LOW)
              and exists (
                  select 1
                  from DetectionEvent d
                  where d.walletAddress = e.walletAddress
                    and d.eventType = e.eventType
                    and (d.status is null or d.status = com.chainwatch.backend.event.domain.EventStatus.NEW)
                    and (d.detectedAt > e.detectedAt
                         or (d.detectedAt = e.detectedAt and d.id > e.id))
              )
            """)
    int triageDuplicateLowRiskBacklog(@Param("reason") String reason, @Param("now") Instant now);

    /** 위험도×처리상태 매트릭스. status null(레거시)은 서비스에서 NEW로 합산한다. */
    @Query("select e.riskLevel, e.status, count(e) from DetectionEvent e group by e.riskLevel, e.status")
    List<Object[]> countGroupByRiskLevelAndStatus();

    /** 선택 기간 기준 이벤트 유형 집계 (탐지 유형 Top N). */
    @Query("""
            select e.eventType, count(e)
            from DetectionEvent e
            where e.detectedAt >= :since
            group by e.eventType
            order by count(e) desc
            """)
    List<Object[]> countGroupByEventTypeSince(@Param("since") Instant since);

    /**
     * 시간 버킷별 탐지 건수를 DB에서 집계한다(행 로드 없이 group by).
     * 결과 행: [bucketEpochSeconds(Number), count(Number)]
     */
    @Query(value = """
            select cast(floor(extract(epoch from e.detected_at) / :bucketSeconds) as bigint) * :bucketSeconds
                       as bucket_epoch,
                   count(*) as cnt
            from detection_events e
            where e.detected_at >= :since
            group by bucket_epoch
            order by bucket_epoch
            """, nativeQuery = true)
    List<Object[]> countByTimeBucketSince(
            @Param("since") Instant since,
            @Param("bucketSeconds") long bucketSeconds
    );

    @Query("select e.riskLevel, count(e) from DetectionEvent e group by e.riskLevel")
    List<Object[]> countGroupByRiskLevel();

    @Query("select e.eventType, count(e) from DetectionEvent e group by e.eventType")
    List<Object[]> countGroupByEventType();

    @Query("select e.status, count(e) from DetectionEvent e group by e.status")
    List<Object[]> countGroupByStatus();

    @Query("""
            select e.walletAddress, count(e), max(e.riskScore), max(e.detectedAt)
            from DetectionEvent e
            group by e.walletAddress
            order by count(e) desc
            """)
    List<Object[]> findTopWalletsByEventCount(Pageable pageable);

    @Query("""
            select count(e), max(e.riskScore), min(e.detectedAt), max(e.detectedAt)
            from DetectionEvent e
            where lower(e.walletAddress) = lower(:wallet)
            """)
    List<Object[]> summarizeWallet(@Param("wallet") String wallet);

    @Query("""
            select e.eventType, count(e)
            from DetectionEvent e
            where lower(e.walletAddress) = lower(:wallet)
            group by e.eventType
            """)
    List<Object[]> countGroupByEventTypeForWallet(@Param("wallet") String wallet);

    @Query("""
            select e.riskLevel, count(e)
            from DetectionEvent e
            where lower(e.walletAddress) = lower(:wallet)
            group by e.riskLevel
            """)
    List<Object[]> countGroupByRiskLevelForWallet(@Param("wallet") String wallet);

    @Override
    @EntityGraph(attributePaths = "transaction")
    Optional<DetectionEvent> findById(Long id);

    @Override
    @EntityGraph(attributePaths = "transaction")
    Page<DetectionEvent> findAll(Specification<DetectionEvent> spec, Pageable pageable);

    default Page<DetectionEvent> search(
            EventType eventType,
            RiskLevel riskLevel,
            EventStatus status,
            String wallet,
            String assignee,
            boolean unassignedOnly,
            String network,
            Instant from,
            Instant to,
            Pageable pageable
    ) {
        return findAll(
                DetectionEventSpecifications.search(
                        eventType, riskLevel, status, wallet, assignee, unassignedOnly, network, from, to),
                pageable);
    }

    // ── 분석가 작업 큐 ─────────────────────────────
    // 레거시 이벤트는 status가 NULL로 저장되어 있고 NEW로 취급하므로 미완료 조건에 포함한다.

    @Query("""
            select count(e) from DetectionEvent e
            where lower(e.assignee) = lower(:assignee) and (e.status is null or e.status in :statuses)
            """)
    long countAssignedOpen(@Param("assignee") String assignee, @Param("statuses") Collection<EventStatus> statuses);

    @Query("""
            select e from DetectionEvent e
            where lower(e.assignee) = lower(:assignee) and (e.status is null or e.status in :statuses)
            order by e.riskScore desc, e.detectedAt asc
            """)
    List<DetectionEvent> findAssignedOpen(
            @Param("assignee") String assignee,
            @Param("statuses") Collection<EventStatus> statuses,
            org.springframework.data.domain.Pageable pageable);

    @Query("""
            select count(e) from DetectionEvent e
            where e.assignee is null and e.riskLevel in :levels and (e.status is null or e.status in :statuses)
            """)
    long countUnassignedOpen(
            @Param("levels") Collection<RiskLevel> levels, @Param("statuses") Collection<EventStatus> statuses);

    @Query("""
            select min(e.detectedAt) from DetectionEvent e
            where e.assignee is null and e.riskLevel in :levels and (e.status is null or e.status in :statuses)
            """)
    Instant findOldestUnassignedOpenDetectedAt(
            @Param("levels") Collection<RiskLevel> levels, @Param("statuses") Collection<EventStatus> statuses);

    @Query("""
            select e from DetectionEvent e
            where e.assignee is null and e.riskLevel in :levels and (e.status is null or e.status in :statuses)
            order by e.riskScore desc, e.detectedAt asc
            """)
    List<DetectionEvent> findUnassignedOpen(
            @Param("levels") Collection<RiskLevel> levels,
            @Param("statuses") Collection<EventStatus> statuses,
            org.springframework.data.domain.Pageable pageable);
}
