package com.chainwatch.backend.event.domain;

import com.chainwatch.backend.common.Addresses;
import com.chainwatch.backend.transaction.domain.Transaction;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Index;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import org.hibernate.annotations.ColumnDefault;

/**
 * (transaction_id, event_type) 유니크 제약은 동시성/재처리/멀티 인스턴스 환경에서
 * 애플리케이션 레벨 exists 체크가 놓치는 중복 저장을 DB 레벨에서 차단한다.
 */
@Entity
@Table(
        name = "detection_events",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_detection_events_transaction_event_type",
                columnNames = {"transaction_id", "event_type"}
        ),
        indexes = {
                @Index(name = "idx_detection_events_detected_at", columnList = "detected_at"),
                @Index(name = "idx_detection_events_risk_level", columnList = "risk_level"),
                @Index(name = "idx_detection_events_wallet_address", columnList = "wallet_address"),
                @Index(name = "idx_detection_events_status", columnList = "status"),
                @Index(name = "idx_detection_events_event_type", columnList = "event_type")
        }
)
public class DetectionEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 50)
    private EventType eventType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private RiskLevel riskLevel;

    @Column(nullable = false)
    private Integer riskScore;

    @Column(nullable = false, length = 500)
    private String summary;

    @Column(nullable = false, length = 100)
    private String walletAddress;

    @Column(nullable = false)
    private Instant detectedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "transaction_id")
    private Transaction transaction;

    /** 이벤트가 발생한 체인. 연결된 트랜잭션에서 파생하며, 레거시 행(null)은 기본 체인으로 간주한다. */
    @Column(length = 50)
    private String network;

    /** 기존 데이터 마이그레이션 없이 컬럼을 추가하기 위해 nullable로 두고, null은 NEW로 간주한다. */
    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    private EventStatus status;

    // --- 분석가 workflow 필드. 전부 nullable 추가 컬럼(additive)이라 기존 데이터와 호환된다. ---

    /** 이벤트 담당 분석가 계정명 */
    @Column(length = 100)
    private String assignee;

    @Column(name = "status_changed_at")
    private Instant statusChangedAt;

    /** RESOLVED 종결 사유 (RESOLVED 전이 시 필수) */
    @Column(name = "resolution_reason", length = 500)
    private String resolutionReason;

    /** 오탐 판정 사유 (FALSE_POSITIVE 전이 시 필수) */
    @Column(name = "false_positive_reason", length = 500)
    private String falsePositiveReason;

    /** 조사 메모 */
    @Column(length = 2000)
    private String notes;

    // --- 룰 evidence 필드. nullable 추가 컬럼(additive)이라 기존 데이터/스키마와 호환된다. ---

    /** 발화한 룰의 버전 (예: "1.0"). 레거시 이벤트는 null. */
    @Column(name = "rule_version", length = 20)
    private String ruleVersion;

    /**
     * 룰이 발화한 이유의 구조화 JSON (rule, ruleVersion, 임계값, 관측값, 매칭 주소 등).
     * 레거시 이벤트는 null일 수 있다.
     */
    @Column(name = "evidence", columnDefinition = "text")
    private String evidence;

    // --- 중복 탐지 병합 필드. nullable 추가 컬럼(additive)이라 기존 데이터와 호환된다. ---

    /**
     * 이 이벤트가 열려 있는 동안 같은 지갑·같은 규칙이 다시 탐지한 횟수(합친 이전 중복 포함).
     * 새 이벤트를 만드는 대신 여기에 더해, 분석가 큐에는 같은 사안이 한 건으로 남는다. 레거시 행은 null(0회).
     */
    @Column(name = "redetection_count")
    private Integer redetectionCount;

    /** 같은 사안이 마지막으로 탐지된 시각. 재탐지가 없었으면 null(= detectedAt). */
    @Column(name = "last_detected_at")
    private Instant lastDetectedAt;

    /**
     * 낙관적 잠금 버전. 수집기의 재탐지 누적과 분석가의 상태 변경이 같은 행을 동시에 고치면
     * 나중에 커밋한 쪽이 앞선 변경을 통째로 덮어쓴다 — 늦은 쪽을 실패시켜 다시 읽게 한다.
     * DB 기본값 0은 이 컬럼이 없던 기존 행과, 배포 중 옛 인스턴스가 넣는 행을 위한 것이다.
     */
    @Version
    @ColumnDefault("0")
    @Column(name = "version", nullable = false)
    private long version;

    protected DetectionEvent() {
    }

    public DetectionEvent(
            EventType eventType,
            RiskLevel riskLevel,
            Integer riskScore,
            String summary,
            String walletAddress,
            Instant detectedAt,
            Transaction transaction
    ) {
        this.eventType = eventType;
        this.riskLevel = riskLevel;
        this.riskScore = riskScore;
        this.summary = summary;
        this.walletAddress = Addresses.normalize(walletAddress);
        this.detectedAt = detectedAt;
        this.transaction = transaction;
        // 이벤트의 체인은 관측된 트랜잭션에서 파생한다(연결이 없으면 기본 체인).
        this.network = transaction != null ? transaction.getNetwork() : Transaction.DEFAULT_NETWORK;
    }

    public Long getId() {
        return id;
    }

    public EventType getEventType() {
        return eventType;
    }

    public RiskLevel getRiskLevel() {
        return riskLevel;
    }

    public Integer getRiskScore() {
        return riskScore;
    }

    public String getSummary() {
        return summary;
    }

    public String getWalletAddress() {
        return walletAddress;
    }

    public Instant getDetectedAt() {
        return detectedAt;
    }

    public Transaction getTransaction() {
        return transaction;
    }

    /** 레거시 행(null)은 기본 체인으로 간주한다. */
    public String getNetwork() {
        return network == null || network.isBlank() ? Transaction.DEFAULT_NETWORK : network;
    }

    public EventStatus getStatus() {
        return status != null ? status : EventStatus.NEW;
    }

    public void changeStatus(EventStatus status) {
        this.status = status;
        this.statusChangedAt = Instant.now();
    }

    public String getAssignee() {
        return assignee;
    }

    public Instant getStatusChangedAt() {
        return statusChangedAt;
    }

    public String getResolutionReason() {
        return resolutionReason;
    }

    public String getFalsePositiveReason() {
        return falsePositiveReason;
    }

    public String getNotes() {
        return notes;
    }

    public String getRuleVersion() {
        return ruleVersion;
    }

    public String getEvidence() {
        return evidence;
    }

    public int getRedetectionCount() {
        return redetectionCount == null ? 0 : redetectionCount;
    }

    /** 같은 사안이 마지막으로 탐지된 시각. 재탐지가 없었으면 최초 탐지 시각이다. */
    public Instant getLastDetectedAt() {
        return lastDetectedAt != null ? lastDetectedAt : detectedAt;
    }

    /** 같은 지갑·같은 규칙이 다시 탐지했을 때, 새 이벤트 대신 이 이벤트에 횟수와 시각을 더한다. */
    public void recordRedetection(Instant redetectedAt) {
        absorb(1, redetectedAt);
    }

    /** 같은 사안으로 먼저 쌓여 있던 중복 이벤트 count건을 이 이벤트로 합친다. latest는 그중 가장 최근 탐지 시각이다. */
    public void absorbDuplicates(int count, Instant latestDetectedAt) {
        absorb(count, latestDetectedAt);
    }

    private void absorb(int count, Instant at) {
        this.redetectionCount = getRedetectionCount() + count;
        if (at != null && at.isAfter(getLastDetectedAt())) {
            this.lastDetectedAt = at;
        }
    }

    /**
     * 같은 사안의 대표 이벤트로 합쳐진 중복 건을 종결한다. 데이터는 지우지 않고, 사유로 대표 이벤트를 가리킨다.
     * 사람이 처리하던 이벤트는 합치지 않으므로 담당자·메모는 건드리지 않는다.
     */
    public void mergeInto(Long representativeId, Instant mergedAt) {
        this.status = EventStatus.RESOLVED;
        this.resolutionReason = "중복 병합: 같은 지갑·규칙의 이벤트 #" + representativeId + "로 합침";
        this.statusChangedAt = mergedAt;
    }

    /** 저장 전 룰 evidence를 부착한다. 기존 생성자 시그니처를 유지하기 위한 별도 메서드. */
    public void attachRuleEvidence(String ruleVersion, String evidenceJson) {
        this.ruleVersion = ruleVersion;
        this.evidence = evidenceJson;
    }

    /**
     * 분석가 workflow 상태 전이 규칙:
     * RESOLVED는 resolutionReason, FALSE_POSITIVE는 falsePositiveReason이 필수다.
     * assignee/notes는 전달된 경우에만 갱신한다(null이면 기존 값 유지).
     * 종결(RESOLVED/FALSE_POSITIVE)을 되돌리면 종결 사유를 지우고, NEW로 되돌리면 담당자도 해제한다.
     */
    public void applyStatusChange(
            EventStatus newStatus,
            String assignee,
            String resolutionReason,
            String falsePositiveReason,
            String notes
    ) {
        if (newStatus == null) {
            throw new IllegalArgumentException("status is required");
        }
        if (newStatus == EventStatus.RESOLVED && isBlank(resolutionReason)) {
            throw new IllegalArgumentException("resolutionReason is required when status is RESOLVED");
        }
        if (newStatus == EventStatus.FALSE_POSITIVE && isBlank(falsePositiveReason)) {
            throw new IllegalArgumentException("falsePositiveReason is required when status is FALSE_POSITIVE");
        }
        boolean reopened = isClosed(this.status) && !isClosed(newStatus);
        if (reopened) {
            // 종결을 되돌리면 이전 종결 사유는 더 이상 사실이 아니다. 사유는 처리 이력에 남아 있다.
            this.resolutionReason = null;
            this.falsePositiveReason = null;
            if (newStatus == EventStatus.NEW) {
                // 신규로 되돌리는 것은 "아무도 맡지 않은 상태"로 큐에 다시 올리는 것이다.
                this.assignee = null;
            }
        }
        this.status = newStatus;
        this.statusChangedAt = Instant.now();
        if (assignee != null) {
            this.assignee = assignee.isBlank() ? null : assignee;
        }
        if (resolutionReason != null && !reopened) {
            this.resolutionReason = resolutionReason;
        }
        if (falsePositiveReason != null && !reopened) {
            this.falsePositiveReason = falsePositiveReason;
        }
        if (notes != null) {
            this.notes = notes.isBlank() ? null : notes;
        }
    }

    private static boolean isClosed(EventStatus status) {
        return status == EventStatus.RESOLVED || status == EventStatus.FALSE_POSITIVE;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
