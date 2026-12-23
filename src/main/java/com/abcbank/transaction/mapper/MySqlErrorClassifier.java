package com.abcbank.transaction.mapper;

import java.sql.SQLException;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;

public final class MySqlErrorClassifier {

    private static final int DUPLICATE_ENTRY = 1062;
    private static final int LOCK_WAIT_TIMEOUT = 1205;
    private static final int DEADLOCK = 1213;

    private MySqlErrorClassifier() {
    }

    public static boolean isLockConflict(Throwable failure) {
        if (failure instanceof PessimisticLockingFailureException) {
            return true;
        }
        if (!(failure instanceof DataAccessException)) {
            return false;
        }
        Throwable cause = ((DataAccessException) failure).getMostSpecificCause();
        if (!(cause instanceof SQLException)) {
            return false;
        }
        int code = ((SQLException) cause).getErrorCode();
        return code == LOCK_WAIT_TIMEOUT || code == DEADLOCK;
    }

    public static boolean isDuplicateKey(DuplicateKeyException failure, String indexName) {
        if (indexName == null || indexName.isBlank()) {
            throw new IllegalArgumentException("An index name is required");
        }
        Throwable cause = failure.getMostSpecificCause();
        if (!(cause instanceof SQLException) || ((SQLException) cause).getErrorCode() != DUPLICATE_ENTRY) {
            return false;
        }

        // 只匹配末尾的索引名，重复值里也可能有同名文本。
        String message = cause.getMessage();
        return message != null && (message.endsWith("'" + indexName + "'")
                || message.endsWith("." + indexName + "'"));
    }
}
