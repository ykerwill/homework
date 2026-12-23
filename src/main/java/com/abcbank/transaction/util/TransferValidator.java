package com.abcbank.transaction.util;

import java.math.BigDecimal;
import java.util.regex.Pattern;

import com.abcbank.transaction.exception.BankingException;

import static com.abcbank.transaction.enums.StatusCode.INVALID_REQUEST;

public final class TransferValidator {

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Pattern AMOUNT = Pattern.compile("[0-9]{1,17}(?:[.][0-9]{1,2})?");
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");

    private TransferValidator() {
    }

    public static void requireTransactionId(String transactionId) {
        requireIdentifier(transactionId, 64);
    }

    public static void requireAccountNo(String accountNo) {
        requireIdentifier(accountNo, 32);
    }

    public static void requireDifferentAccounts(String sourceAccountNo, String destinationAccountNo) {
        requireAccountNo(sourceAccountNo);
        requireAccountNo(destinationAccountNo);
        if (sourceAccountNo.equals(destinationAccountNo)) {
            throw new BankingException(INVALID_REQUEST);
        }
    }

    public static void requireCurrencyCode(String currencyCode) {
        if (isSupportedCurrency(currencyCode)) {
            return;
        }
        // 这里只检查币种格式。不支持的币种也要记录拒绝原因。
        if (currencyCode == null || !CURRENCY.matcher(currencyCode).matches()) {
            throw new BankingException(INVALID_REQUEST);
        }
    }

    public static boolean isSupportedCurrency(String currencyCode) {
        return "CNY".equals(currencyCode);
    }

    public static BigDecimal parseAmount(String text) {
        if (text == null || !AMOUNT.matcher(text).matches()) {
            throw new BankingException(INVALID_REQUEST);
        }
        return new BigDecimal(text);
    }

    public static BigDecimal normalizeAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.scale() < 0
                || amount.scale() > 2 || amount.precision() - amount.scale() > 17) {
            throw new BankingException(INVALID_REQUEST);
        }
        return amount.setScale(2);
    }

    private static void requireIdentifier(String value, int maxLength) {
        if (value == null || value.length() > maxLength || !IDENTIFIER.matcher(value).matches()) {
            throw new BankingException(INVALID_REQUEST);
        }
    }

    public static String normalizeNote(String note) {
        if (note == null) {
            return null;
        }
        String normalized = note.strip();
        if (normalized.codePointCount(0, normalized.length()) > 140 || hasInvalidCharacters(note)) {
            throw new BankingException(INVALID_REQUEST);
        }
        return normalized.isEmpty() ? null : normalized;
    }

    private static boolean hasInvalidCharacters(String text) {
        return text.codePoints().anyMatch(c -> Character.isISOControl(c)
                || Character.getType(c) == Character.SURROGATE);
    }
}
