package com.aryan.dakiya.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.CannotCreateTransactionException;

class StorageFailuresTest {

    @Test
    void connectionProblemsMeanUnavailable() {
        assertThat(StorageFailures.isUnavailable(new DataAccessResourceFailureException("down"))).isTrue();
        assertThat(StorageFailures.isUnavailable(new CannotGetJdbcConnectionException("pool timeout"))).isTrue();
        assertThat(StorageFailures.isUnavailable(new CannotCreateTransactionException("no connection"))).isTrue();
    }

    @Test
    void postgresShuttingDownWrappedByHibernateMeansUnavailable() {
        // What failure test 4 saw: SQL state 57P01, reported by Hibernate as a generic JpaSystemException.
        SQLException shutdown = new SQLException("FATAL: terminating connection due to administrator command", "57P01");
        assertThat(StorageFailures.isUnavailable(new JpaSystemException(new RuntimeException("JDBC exception", shutdown))))
                .isTrue();
        assertThat(StorageFailures.isUnavailable(new RuntimeException(new SQLException("I/O error", "08006")))).isTrue();
    }

    @Test
    void programmingErrorsAreNotHiddenAs503() {
        assertThat(StorageFailures.isUnavailable(
                new BadSqlGrammarException("query", "SELEC 1", new SQLException("syntax error", "42601")))).isFalse();
        assertThat(StorageFailures.isUnavailable(new IllegalStateException("bug"))).isFalse();
        assertThat(StorageFailures.isUnavailable(new RuntimeException(new SQLException("no state")))).isFalse();
    }
}
