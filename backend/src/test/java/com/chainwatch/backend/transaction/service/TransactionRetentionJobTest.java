package com.chainwatch.backend.transaction.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chainwatch.backend.event.domain.DetectionEvent;
import com.chainwatch.backend.event.domain.EventType;
import com.chainwatch.backend.event.domain.RiskLevel;
import com.chainwatch.backend.transaction.config.TransactionRetentionProperties;
import com.chainwatch.backend.transaction.domain.Transaction;
import com.chainwatch.backend.transaction.repository.TransactionRepository;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.test.util.ReflectionTestUtils;

/** 오래된 거래 정리: 보관 기간·건수를 넘은 거래만 지우고, 탐지 이벤트가 참조하는 거래는 남긴다. */
// 내장 H2에서 도는 슬라이스 테스트다. 환경 변수로 Flyway·validate를 켠 실행(CI의 PostgreSQL 작업)에서도
// PostgreSQL 문법의 마이그레이션이 H2에 적용되지 않게 고정한다.
@DataJpaTest(properties = {"spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
class TransactionRetentionJobTest {

    private static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");

    @Autowired
    private TransactionRepository repository;

    @Autowired
    private TestEntityManager entityManager;

    @Test
    void deletesOnlyOldTransactionsThatNoEventReferences() {
        Transaction oldPlain = save("0xold", NOW.minus(Duration.ofDays(10)));
        Transaction oldWithEvent = save("0xold-event", NOW.minus(Duration.ofDays(10)));
        Transaction recent = save("0xrecent", NOW.minus(Duration.ofDays(1)));
        entityManager.persistAndFlush(new DetectionEvent(
                EventType.LARGE_TRANSFER, RiskLevel.HIGH, 85, "요약", "0xwallet", NOW, oldWithEvent));

        long deleted = job(7, 0, 1000, 10).purgeNow(NOW);
        entityManager.clear();

        assertThat(deleted).isEqualTo(1);
        assertThat(repository.findById(oldPlain.getId())).isEmpty();
        assertThat(repository.findById(oldWithEvent.getId())).isPresent();
        assertThat(repository.findById(recent.getId())).isPresent();
    }

    /** 수집 시각이 없는 예전 행은 블록 시각으로 보관 기간을 판단한다. */
    @Test
    void usesBlockTimeForLegacyRowsWithoutCollectedTime() {
        Transaction legacyOld = save("0xlegacy-old", NOW.minus(Duration.ofDays(1)));
        Transaction legacyRecent = save("0xlegacy-recent", NOW.minus(Duration.ofDays(1)));
        entityManager.getEntityManager().createNativeQuery(
                "update transactions set collected_at = null, timestamp = :ts where tx_hash = '0xlegacy-old'")
                .setParameter("ts", NOW.minus(Duration.ofDays(30))).executeUpdate();
        entityManager.getEntityManager().createNativeQuery(
                "update transactions set collected_at = null where tx_hash = '0xlegacy-recent'").executeUpdate();
        entityManager.clear();

        long deleted = job(7, 0, 1000, 10).purgeNow(NOW);
        entityManager.clear();

        assertThat(deleted).isEqualTo(1);
        assertThat(repository.findById(legacyOld.getId())).isEmpty();
        assertThat(repository.findById(legacyRecent.getId())).isPresent();
    }

    /** 건수 상한: 최근 N건만 남긴다(기간 조건 없이도 동작). */
    @Test
    void keepsOnlyMostRecentRowsWhenRowCapIsSet() {
        Transaction first = save("0x01", NOW.minus(Duration.ofHours(3)));
        Transaction second = save("0x02", NOW.minus(Duration.ofHours(2)));
        Transaction third = save("0x03", NOW.minus(Duration.ofHours(1)));

        long deleted = job(0, 2, 1000, 10).purgeNow(NOW);
        entityManager.clear();

        assertThat(deleted).isEqualTo(1);
        assertThat(repository.findById(first.getId())).isEmpty();
        assertThat(repository.findById(second.getId())).isPresent();
        assertThat(repository.findById(third.getId())).isPresent();
    }

    /** 한 주기에 지우는 양을 제한한다: 묶음 크기 2 × 최대 2묶음 = 4건. 나머지는 다음 주기에 지운다. */
    @Test
    void limitsDeletionPerRunAndContinuesNextRun() {
        for (int i = 0; i < 5; i++) {
            save("0xold-" + i, NOW.minus(Duration.ofDays(10)));
        }
        TransactionRetentionJob job = job(7, 0, 2, 2);

        assertThat(job.purgeNow(NOW)).isEqualTo(4);
        assertThat(job.purgeNow(NOW)).isEqualTo(1);
        assertThat(job.purgeNow(NOW)).isZero();
    }

    @Test
    void doesNothingWhenNoLimitIsConfigured() {
        save("0xold", NOW.minus(Duration.ofDays(100)));

        assertThat(job(0, 0, 1000, 10).purgeNow(NOW)).isZero();
        assertThat(repository.count()).isEqualTo(1);
    }

    private TransactionRetentionJob job(long maxAgeDays, long maxRows, int batchSize, int maxBatches) {
        return new TransactionRetentionJob(
                new TransactionRetentionProperties(true, maxAgeDays, maxRows, batchSize, maxBatches), repository);
    }

    private Transaction save(String hash, Instant collectedAt) {
        Transaction transaction = new Transaction(
                hash, "0xfrom", "0xto", BigDecimal.ONE, BigDecimal.ZERO, 1L, collectedAt, null);
        ReflectionTestUtils.setField(transaction, "collectedAt", collectedAt);
        return repository.saveAndFlush(transaction);
    }
}
