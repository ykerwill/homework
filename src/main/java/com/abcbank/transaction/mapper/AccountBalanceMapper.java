package com.abcbank.transaction.mapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import com.abcbank.transaction.entity.AccountBalance;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Mapper
public interface AccountBalanceMapper {

    AccountBalance findByAccountNo(@Param("accountNo") String accountNo);

    /** 如果只有一方开户，查询只返回一条记录。 */
    @Transactional(propagation = Propagation.MANDATORY)
    List<AccountBalance> lockAccounts(@Param("sourceAccountNo") String sourceAccountNo,
                                      @Param("destinationAccountNo") String destinationAccountNo);

    @Transactional(propagation = Propagation.MANDATORY)
    int transferFunds(@Param("sourceAccountNo") String sourceAccountNo,
                      @Param("destinationAccountNo") String destinationAccountNo,
                      @Param("transactionAmount") BigDecimal transactionAmount,
                      @Param("postingDatetime") Instant postingDatetime);
}
