package com.abcbank.transaction.service;

import java.time.Instant;

import com.abcbank.transaction.dto.TransferRequest;
import com.abcbank.transaction.entity.TransactionDetail;

public interface TransferPostingService {

    /** 业务拒绝要保留交易明细，发生异常则整笔回滚。 */
    TransactionDetail post(TransferRequest request, Instant received);
}
