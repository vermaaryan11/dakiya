package com.aryan.dakiya.common;

import java.sql.SQLException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * Decides whether an exception means "the database cannot be reached right now".
 *
 * <p>Such errors must reach the caller as 503 ("retry later"), not 500. Spring does not always
 * say so with one exception type: when PostgreSQL shuts down it ends open connections with SQL
 * state 57P01, and Hibernate reports that as a generic JpaSystemException. So we also look at the
 * SQL state of every cause: class 08 (connection exception) and 57 (operator intervention, such as
 * a shutdown) mean the database is unavailable.
 */
public final class StorageFailures {

    private StorageFailures() {
    }

    public static boolean isUnavailable(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof DataAccessResourceFailureException || t instanceof CannotCreateTransactionException) {
                return true;
            }
            if (t instanceof SQLException sql && sql.getSQLState() != null
                    && (sql.getSQLState().startsWith("08") || sql.getSQLState().startsWith("57"))) {
                return true;
            }
        }
        return false;
    }
}
