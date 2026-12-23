package com.abcbank.transaction.enums;

import com.fasterxml.jackson.annotation.JsonValue;

/** 接口返回四位代码，交易明细存枚举名。 */
public enum StatusCode {

    SUCCESS("0000", "成功"),
    INVALID_REQUEST("1001", "请求参数无效"),
    IDEMPOTENCY_CONFLICT("1003", "交易 ID 与原指令冲突"),
    ACCOUNT_UNAVAILABLE("2001", "账户不可用"),
    INSUFFICIENT_FUNDS("2002", "余额不足"),
    CURRENCY_MISMATCH("2003", "币种不符"),
    BALANCE_LIMIT_EXCEEDED("2004", "余额超限"),
    TEMPORARILY_UNAVAILABLE("9001", "服务暂时不可用"),
    RESULT_UNKNOWN("9002", "交易结果待确认"),
    INTERNAL_ERROR("9999", "内部错误");

    private final String code;
    private final String message;

    StatusCode(String code, String message) {
        this.code = code;
        this.message = message;
    }

    @JsonValue
    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public boolean isTransferRejection() {
        return this == ACCOUNT_UNAVAILABLE || this == INSUFFICIENT_FUNDS
                || this == CURRENCY_MISMATCH || this == BALANCE_LIMIT_EXCEEDED;
    }
}
