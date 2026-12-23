package com.abcbank.transaction.mapper;

import java.sql.SQLException;

import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.QueryTimeoutException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MySqlErrorClassifierTest {

    @Test
    void matchesOnlyTheNamedIndexInDuplicateEntryErrors() {
        assertTrue(MySqlErrorClassifier.isDuplicateKey(duplicate("abc", "uk_ref", 1062), "uk_ref"));
        assertTrue(MySqlErrorClassifier.isDuplicateKey(duplicate("abc", "orders.uk_ref", 1062), "uk_ref"));
        assertFalse(MySqlErrorClassifier.isDuplicateKey(duplicate("uk_ref", "PRIMARY", 1062), "uk_ref"));
        assertFalse(MySqlErrorClassifier.isDuplicateKey(duplicate("abc", "orders.other_uk_ref", 1062), "uk_ref"));
        assertFalse(MySqlErrorClassifier.isDuplicateKey(duplicate("abc", "uk_ref", 9999), "uk_ref"));
        assertFalse(MySqlErrorClassifier.isDuplicateKey(new DuplicateKeyException("uk_ref"), "uk_ref"));
        SQLException noIndex = new SQLException(null, "23000", 1062);
        assertFalse(MySqlErrorClassifier.isDuplicateKey(new DuplicateKeyException("duplicate", noIndex), "uk_ref"));
    }

    @Test
    void distinguishesLockConflictsFromUncertainFailures() {
        assertTrue(MySqlErrorClassifier.isLockConflict(new CannotAcquireLockException("lock")));
        for (int code : new int[] {1205, 1213}) {
            SQLException sql = new SQLException("lock", "HY000", code);
            assertTrue(MySqlErrorClassifier.isLockConflict(new DataAccessResourceFailureException("write", sql)));
        }
        assertFalse(MySqlErrorClassifier.isLockConflict(new QueryTimeoutException("timeout")));
        assertFalse(MySqlErrorClassifier.isLockConflict(new DataAccessResourceFailureException("connection")));
        assertFalse(MySqlErrorClassifier.isLockConflict(duplicate("abc", "uk_ref", 1062)));
    }

    private DuplicateKeyException duplicate(String value, String index, int code) {
        String message = "Duplicate entry '" + value + "' for key '" + index + "'";
        return new DuplicateKeyException("duplicate", new SQLException(message, "23000", code));
    }
}
