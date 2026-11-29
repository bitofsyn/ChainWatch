package com.chainwatch.backend.collector.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class DuplicateCollectionTest {

    @Test
    void findsUniqueViolationDeepInCauseChain() {
        SQLException sql = new SQLException(
                "ERROR: duplicate key value violates unique constraint \"uk_tx\"\n  Detail: Key (tx_hash)=(0xabc) already exists.",
                "23505");
        RuntimeException failure = new DataIntegrityViolationException(
                "could not execute statement", new IllegalStateException("hibernate wrapper", sql));

        assertThat(DuplicateCollection.uniqueViolationMessage(failure))
                .hasValue("ERROR: duplicate key value violates unique constraint \"uk_tx\" "
                        + "Detail: Key (tx_hash)=(0xabc) already exists.");
    }

    @Test
    void ignoresOtherConstraintViolations() {
        SQLException notNull = new SQLException("null value in column \"from_address\"", "23502");

        assertThat(DuplicateCollection.uniqueViolationMessage(
                new DataIntegrityViolationException("could not execute statement", notNull))).isEmpty();
    }

    @Test
    void ignoresFailuresWithoutSqlCause() {
        assertThat(DuplicateCollection.uniqueViolationMessage(new IllegalStateException("rpc down"))).isEmpty();
        assertThat(DuplicateCollection.uniqueViolationMessage(null)).isEmpty();
    }
}
