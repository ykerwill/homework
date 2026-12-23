package com.abcbank.transaction.web.support;

import com.abcbank.transaction.dto.ErrorResponse;
import com.abcbank.transaction.enums.StatusCode;
import com.abcbank.transaction.exception.BankingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> invalidRequest() {
        LOG.debug("Invalid request");
        return error(HttpStatus.BAD_REQUEST, StatusCode.INVALID_REQUEST);
    }

    @ExceptionHandler(BankingException.class)
    public ResponseEntity<ErrorResponse> serviceFailure(BankingException failure) {
        StatusCode code = failure.getErrorCode();
        if (code.isTransferRejection()) {
            LOG.debug("Request declined code={}", code.getCode());
            return error(HttpStatus.OK, code);
        }
        switch (code) {
            case INVALID_REQUEST:
                return invalidRequest();
            case IDEMPOTENCY_CONFLICT:
                LOG.debug("Transaction ID reused with a different instruction");
                return error(HttpStatus.CONFLICT, code);
            case TEMPORARILY_UNAVAILABLE:
            case RESULT_UNKNOWN:
                Throwable cause = failure.getCause();
                if (cause == null && failure.getSuppressed().length > 0) {
                    cause = failure.getSuppressed()[0];
                }
                if (cause == null && code == StatusCode.RESULT_UNKNOWN) {
                    LOG.debug("No committed receipt found");
                } else {
                    LOG.warn("Request failed code={} reason={} cause={}", code.getCode(), code,
                            cause == null ? "-" : NestedExceptionUtils.getMostSpecificCause(cause).getClass().getName());
                }
                return error(HttpStatus.SERVICE_UNAVAILABLE, code);
            default:
                return unexpected(failure);
        }
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> unexpected(Exception failure) {
        if (failure instanceof org.springframework.web.ErrorResponse) {
            org.springframework.web.ErrorResponse mvc = (org.springframework.web.ErrorResponse) failure;
            if (mvc.getStatusCode().is4xxClientError()) {
                return ResponseEntity.status(mvc.getStatusCode()).headers(mvc.getHeaders())
                        .contentType(MediaType.APPLICATION_JSON).body(new ErrorResponse(StatusCode.INVALID_REQUEST));
            }
        }
        Throwable root = NestedExceptionUtils.getMostSpecificCause(failure);
        StackTraceElement[] trace = root.getStackTrace();
        LOG.error("Unhandled API error code={} exception={} cause={} origin={}",
                StatusCode.INTERNAL_ERROR.getCode(), failure.getClass().getName(), root.getClass().getName(),
                trace.length == 0 ? "-" : trace[0]);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, StatusCode.INTERNAL_ERROR);
    }

    private ResponseEntity<ErrorResponse> error(HttpStatus status, StatusCode code) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorResponse(code));
    }
}
