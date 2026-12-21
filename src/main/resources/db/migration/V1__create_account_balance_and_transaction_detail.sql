-- MySQL 8.4 / InnoDB. The caller selects the schema. All timestamps are UTC.
-- Application code validates the decimal scale before binding BigDecimal.
CREATE TABLE account_balance (
    account_no         VARCHAR(32)   NOT NULL COMMENT '账号，保留前导零',
    currency_code      CHAR(3)       NOT NULL COMMENT '账户币种',
    account_status     VARCHAR(16)   NOT NULL COMMENT 'ACTIVE 正常，FROZEN 冻结，CLOSED 已销户',
    balance_amount     DECIMAL(19,2) NOT NULL COMMENT '当前余额，单位为元',
    updated_datetime   DATETIME(6)   NOT NULL COMMENT '服务端最后更新时间，UTC',

    PRIMARY KEY (account_no),
    CONSTRAINT ck_account_no CHECK (
        CHAR_LENGTH(account_no) > 0 AND account_no = TRIM(account_no)
    ),
    CONSTRAINT ck_account_currency CHECK (currency_code = 'CNY'),
    CONSTRAINT ck_account_status CHECK (account_status IN ('ACTIVE', 'FROZEN', 'CLOSED')),
    CONSTRAINT ck_account_balance CHECK (balance_amount >= 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_bin
  COMMENT = '账户余额，每个账号一行';

-- Rejected requests can refer to a missing account. Account existence and
-- eligibility for a successful transfer are checked inside the posting transaction.
CREATE TABLE transaction_detail (
    transaction_id         VARCHAR(64)   NOT NULL COMMENT '全局幂等键，区分大小写',
    transaction_type_code  VARCHAR(32)   NOT NULL COMMENT '交易类型',
    channel_code           VARCHAR(16)   NOT NULL COMMENT '首次受理渠道',
    source_account_no      VARCHAR(32)   NOT NULL COMMENT '转出账号',
    destination_account_no VARCHAR(32)   NOT NULL COMMENT '转入账号',
    currency_code          CHAR(3)       NOT NULL COMMENT '请求币种，拒绝时保留原值',
    transaction_amount     DECIMAL(19,2) NOT NULL COMMENT '转账金额，CNY 按元计',
    transaction_note       VARCHAR(140)  NULL COMMENT '规范化后的转账附言',
    transaction_datetime   DATETIME(6)   NOT NULL COMMENT '服务端受理时间，UTC',
    posting_datetime       DATETIME(6)   NULL COMMENT '成功入账时间，UTC',
    transaction_status     VARCHAR(16)   NOT NULL COMMENT '已确认终态 SUCCESS 或 FAILED',
    status_code            VARCHAR(32)   NULL COMMENT '仅业务拒绝时记录原因码',

    PRIMARY KEY (transaction_id),
    CONSTRAINT ck_tx_id CHECK (
        CHAR_LENGTH(transaction_id) > 0 AND transaction_id = TRIM(transaction_id)
    ),
    CONSTRAINT ck_tx_type CHECK (transaction_type_code = 'INTERNAL_TRANSFER'),
    CONSTRAINT ck_tx_channel CHECK (channel_code = 'API'),
    CONSTRAINT ck_tx_accounts CHECK (
        CHAR_LENGTH(source_account_no) > 0
        AND source_account_no = TRIM(source_account_no)
        AND CHAR_LENGTH(destination_account_no) > 0
        AND destination_account_no = TRIM(destination_account_no)
        AND source_account_no <> destination_account_no
    ),
    CONSTRAINT ck_tx_currency CHECK (REGEXP_LIKE(currency_code, '^[A-Z]{3}$', 'c')),
    CONSTRAINT ck_tx_amount CHECK (transaction_amount > 0),
    CONSTRAINT ck_tx_note CHECK (
        transaction_note IS NULL OR CHAR_LENGTH(TRIM(transaction_note)) > 0
    ),
    CONSTRAINT ck_tx_time CHECK (
        posting_datetime IS NULL OR posting_datetime >= transaction_datetime
    ),
    CONSTRAINT ck_tx_result CHECK (
        (transaction_status = 'SUCCESS'
            AND currency_code = 'CNY'
            AND posting_datetime IS NOT NULL
            AND status_code IS NULL)
        OR
        (transaction_status = 'FAILED'
            AND posting_datetime IS NULL
            AND status_code IS NOT NULL
            AND status_code IN ('ACCOUNT_UNAVAILABLE', 'INSUFFICIENT_FUNDS',
                                'CURRENCY_MISMATCH', 'BALANCE_LIMIT_EXCEEDED'))
    )
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_bin
  COMMENT = '转账终态明细，同一交易 ID 只保留一条结果';
