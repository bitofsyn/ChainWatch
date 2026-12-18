package com.chainwatch.backend.event.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chainwatch.backend.event.domain.DetectionEvent;
import com.chainwatch.backend.event.domain.EventStatus;
import com.chainwatch.backend.event.domain.EventType;
import com.chainwatch.backend.event.domain.RiskLevel;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.dao.OptimisticLockingFailureException;

/** 재탐지 누적(수집기)과 상태 변경(분석가)이 같은 이벤트를 동시에 고칠 때 늦은 쪽이 앞선 변경을 덮지 않는다. */
// 내장 H2에서 도는 슬라이스 테스트다. 환경 변수로 Flyway·validate를 켠 실행(CI의 PostgreSQL 작업)에서도
// PostgreSQL 문법의 마이그레이션이 H2에 적용되지 않게 고정한다.
@DataJpaTest(properties = {"spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
class DetectionEventOptimisticLockTest {

    @Autowired
    private DetectionEventRepository repository;

    @Autowired
    private TestEntityManager entityManager;

    @Test
    void staleCopyCannotOverwriteAChangeCommittedAfterItWasRead() {
        Long id = entityManager.persistAndFlush(new DetectionEvent(
                EventType.LARGE_TRANSFER, RiskLevel.HIGH, 85, "요약", "0xwallet", Instant.now(), null)).getId();

        // 분석가가 읽어 둔 사본(영속성 컨텍스트 밖).
        DetectionEvent analystCopy = repository.findById(id).orElseThrow();
        entityManager.detach(analystCopy);

        // 그 사이 수집기가 재탐지를 누적해 커밋.
        DetectionEvent collectorCopy = repository.findById(id).orElseThrow();
        collectorCopy.recordRedetection(Instant.now());
        entityManager.flush();
        entityManager.clear();

        analystCopy.applyStatusChange(EventStatus.INVESTIGATING, "analyst", null, null, null);
        assertThatThrownBy(() -> repository.saveAndFlush(analystCopy))
                .isInstanceOf(OptimisticLockingFailureException.class);

        entityManager.clear();
        assertThat(repository.findById(id).orElseThrow().getRedetectionCount()).isEqualTo(1);
    }
}
