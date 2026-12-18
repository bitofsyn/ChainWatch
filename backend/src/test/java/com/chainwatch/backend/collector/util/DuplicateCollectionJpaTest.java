package com.chainwatch.backend.collector.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.chainwatch.backend.transaction.domain.Transaction;
import com.chainwatch.backend.transaction.repository.TransactionRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;

/** 실제 저장소가 던지는 예외에서도 다른 인스턴스가 먼저 저장한 블록을 알아본다. */
// 내장 H2에서 도는 슬라이스 테스트다. 환경 변수로 Flyway·validate를 켠 실행(CI의 PostgreSQL 작업)에서도
// PostgreSQL 문법의 마이그레이션이 H2에 적용되지 않게 고정한다.
@DataJpaTest(properties = {"spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
class DuplicateCollectionJpaTest {

    @Autowired
    private TransactionRepository repository;

    @Test
    void recognizesTxHashAlreadyStoredByAnotherInstance() {
        repository.saveAndFlush(transaction("0xdup"));

        Throwable failure = catchThrowable(() -> repository.saveAll(List.of(transaction("0xdup"))));

        assertThat(failure).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(DuplicateCollection.uniqueViolationMessage(failure)).isPresent();
    }

    private static Transaction transaction(String hash) {
        return new Transaction(hash, "0xfrom", "0xto", BigDecimal.ONE, BigDecimal.ZERO, 1L,
                Instant.parse("2026-11-29T07:06:15Z"), null);
    }
}
