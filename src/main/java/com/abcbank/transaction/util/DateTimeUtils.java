package com.abcbank.transaction.util;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

public final class DateTimeUtils {

    private DateTimeUtils() {
    }

    /** 与 MySQL DATETIME(6) 的精度保持一致。 */
    public static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
