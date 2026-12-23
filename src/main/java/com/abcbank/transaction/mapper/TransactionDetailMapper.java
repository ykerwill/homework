package com.abcbank.transaction.mapper;

import com.abcbank.transaction.entity.TransactionDetail;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Mapper
public interface TransactionDetailMapper {

    String TRANSACTION_ID_INDEX = "uk_transaction_id";

    TransactionDetail findByTransactionId(@Param("transactionId") String transactionId);

    /** 交易 ID 重复时，等事务回滚后再查原交易。 */
    @Transactional(propagation = Propagation.MANDATORY)
    int insertDetail(TransactionDetail detail);
}
