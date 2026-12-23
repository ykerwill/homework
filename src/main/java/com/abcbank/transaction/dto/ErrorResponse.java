package com.abcbank.transaction.dto;

import com.abcbank.transaction.enums.StatusCode;

public final class ErrorResponse {

    private final String statusCode;

    public ErrorResponse(StatusCode code) {
        if (code == StatusCode.SUCCESS) {
            throw new IllegalArgumentException("Expected a non-success code");
        }
        this.statusCode = code.getCode();
    }

    public String getStatusCode() {
        return statusCode;
    }
}
