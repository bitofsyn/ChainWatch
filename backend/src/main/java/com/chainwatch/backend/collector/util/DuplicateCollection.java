package com.chainwatch.backend.collector.util;

import java.sql.SQLException;
import java.util.Optional;

/**
 * 다른 인스턴스가 같은 블록을 먼저 저장해 생긴 유일 제약 위반을 찾아낸다.
 *
 * <p>Render처럼 무중단 배포를 하면 새 인스턴스가 준비될 때까지 옛 인스턴스도 수집을 계속하므로,
 * 두 수집기가 같은 블록의 tx_hash를 동시에 저장하려다 충돌할 수 있다. 이때 블록 트랜잭션은
 * 통째로 롤백되고 다음 수집이 저장된 위치부터 이어 가므로 오류로 세지 않는다.
 */
public final class DuplicateCollection {

    /** SQL 표준 unique_violation. PostgreSQL과 H2 모두 이 값을 쓴다. */
    static final String UNIQUE_VIOLATION_SQL_STATE = "23505";
    private static final int MAX_CAUSE_DEPTH = 16;

    private DuplicateCollection() {
    }

    /** 원인 체인에 유일 제약 위반이 있으면 그 DB 메시지를 한 줄로 돌려준다. */
    public static Optional<String> uniqueViolationMessage(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (current instanceof SQLException sqlException
                    && UNIQUE_VIOLATION_SQL_STATE.equals(sqlException.getSQLState())) {
                String message = sqlException.getMessage() == null ? "" : sqlException.getMessage();
                return Optional.of(message.replaceAll("\\s+", " ").trim());
            }
            current = current.getCause();
        }
        return Optional.empty();
    }
}
