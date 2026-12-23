package com.abcbank.transaction.util;

public final class LogUtils {

    private LogUtils() {
    }

    public static String maskAccountNo(String accountNo) {
        return accountNo.length() <= 4 ? "****" : "****" + accountNo.substring(accountNo.length() - 4);
    }
}
