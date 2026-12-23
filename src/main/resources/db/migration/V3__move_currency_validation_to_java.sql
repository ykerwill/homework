-- 币种格式及转账币种由 Java 校验。保留成功、失败和入账时间之间的约束。
ALTER TABLE transaction_detail
    DROP CHECK ck_tx_currency,
    DROP CHECK ck_tx_result,
    ADD CONSTRAINT ck_tx_outcome CHECK (
        (transaction_status = 'SUCCESS'
            AND posting_datetime IS NOT NULL
            AND status_code IS NULL)
        OR
        (transaction_status = 'FAILED'
            AND posting_datetime IS NULL
            AND status_code IS NOT NULL
            AND status_code IN ('ACCOUNT_UNAVAILABLE', 'INSUFFICIENT_FUNDS',
                                'CURRENCY_MISMATCH', 'BALANCE_LIMIT_EXCEEDED'))
    );

ALTER TABLE account_balance DROP CHECK ck_account_currency;
