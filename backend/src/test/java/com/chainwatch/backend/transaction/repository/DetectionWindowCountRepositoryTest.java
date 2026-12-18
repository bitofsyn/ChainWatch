package com.chainwatch.backend.transaction.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.chainwatch.backend.transaction.domain.Transaction;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;

/** 반복 이체·자금 분산 룰이 쓰는 집계 쿼리의 시간 창 경계와 주소 비교 규칙. */
// 내장 H2에서 도는 슬라이스 테스트다. 환경 변수로 Flyway·validate를 켠 실행(CI의 PostgreSQL 작업)에서도
// PostgreSQL 문법의 마이그레이션이 H2에 적용되지 않게 고정한다.
@DataJpaTest(properties = {"spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
class DetectionWindowCountRepositoryTest {

    private static final Instant WINDOW_START = Instant.parse("2026-06-01T12:00:00Z");
    private static final String SENDER = "0xsender";

    @Autowired
    private TransactionRepository repository;

    @Test
    void transferCountIncludesWindowStartAndExcludesEarlierRows() {
        save("0x01", SENDER, "0xa", WINDOW_START.minusMillis(1));
        save("0x02", SENDER, "0xa", WINDOW_START);
        save("0x03", SENDER, "0xa", WINDOW_START.plus(Duration.ofMinutes(5)));
        repository.flush();

        assertThat(repository.countRecentTransfersFromAddress(SENDER, WINDOW_START)).isEqualTo(2);
    }

    @Test
    void transferCountMatchesSenderCaseInsensitivelyAndIgnoresOtherSenders() {
        save("0x01", "0xSENDER", "0xa", WINDOW_START);
        save("0x02", SENDER, "0xb", WINDOW_START);
        save("0x03", "0xsomeoneelse", "0xa", WINDOW_START);
        // 받는 쪽으로만 등장한 거래는 보낸 횟수에 들어가지 않는다
        save("0x04", "0xsomeoneelse", SENDER, WINDOW_START);
        repository.flush();

        assertThat(repository.countRecentTransfersFromAddress("0xSender", WINDOW_START)).isEqualTo(2);
        assertThat(repository.countRecentTransfersFromAddress("0xnobody", WINDOW_START)).isZero();
    }

    @Test
    void distinctRecipientCountCollapsesRepeatsAndCaseVariants() {
        save("0x01", SENDER, "0xa", WINDOW_START);
        save("0x02", SENDER, "0xa", WINDOW_START.plusSeconds(1));
        save("0x03", SENDER, "0xA", WINDOW_START.plusSeconds(2));
        save("0x04", SENDER, "0xb", WINDOW_START.plusSeconds(3));
        repository.flush();

        assertThat(repository.countDistinctRecipientsFromAddress(SENDER, WINDOW_START)).isEqualTo(2);
        // 같은 거래들이 횟수로는 4건이다
        assertThat(repository.countRecentTransfersFromAddress(SENDER, WINDOW_START)).isEqualTo(4);
    }

    @Test
    void distinctRecipientCountSkipsContractCreationAndRowsBeforeWindow() {
        save("0x01", SENDER, "0xa", WINDOW_START);
        // 컨트랙트 생성 거래는 받는 사람이 없으므로 수신자 수에 넣지 않는다
        save("0x02", SENDER, "CONTRACT_CREATION", WINDOW_START);
        save("0x03", SENDER, "0xold", WINDOW_START.minusMillis(1));
        repository.flush();

        assertThat(repository.countDistinctRecipientsFromAddress(SENDER, WINDOW_START)).isEqualTo(1);
    }

    private void save(String txHash, String from, String to, Instant timestamp) {
        repository.save(new Transaction(txHash, from, to, BigDecimal.ONE, BigDecimal.ZERO, 100L, timestamp, null));
    }
}
