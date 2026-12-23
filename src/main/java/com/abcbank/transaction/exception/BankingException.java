package com.abcbank.transaction.exception;

import com.abcbank.transaction.enums.StatusCode;

public final class BankingException extends RuntimeException {

    private final StatusCode errorCode;

    public BankingException(StatusCode errorCode) {
        this(errorCode, null);
    }

    public BankingException(StatusCode errorCode, Throwable cause) {
        super(errorCode.getMessage(), cause);
        if (errorCode == StatusCode.SUCCESS) {
            throw new IllegalArgumentException("Success cannot be an exception");
        }
        this.errorCode = errorCode;
    }

    public StatusCode getErrorCode() {
        return errorCode;
    }
}
