package com.abcbank.transaction.service;

import com.abcbank.transaction.dto.TransferReceipt;
import com.abcbank.transaction.dto.TransferRequest;

public interface TransferService {

    /** 交易 ID 和内容都相同时，返回原回执。 */
    TransferReceipt transfer(TransferRequest request);

    /** 查不到回执时抛出 RESULT_UNKNOWN，不能据此判定转账失败。 */
    TransferReceipt getReceipt(String transactionId);
}
