-- 既有明细由 MySQL 分配内部主键，调用方的交易 ID 和原始结果保持不变。
ALTER TABLE transaction_detail
    DROP PRIMARY KEY,
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '明细内部主键' FIRST,
    ADD PRIMARY KEY (id),
    ADD UNIQUE KEY uk_transaction_id (transaction_id);
