// Run with MySQL Shell (--mysql --js) against the empty, migrated test schema.
// No schema changes. All sample rows are rolled back, even on a failed assertion.
function checkSchema(db) {
    function sql(statement, args) {
        return db.runSql(statement, args || []);
    }

    function assertTrue(value, label) {
        if (!value) {
            throw new Error("FAIL " + label);
        }
        print("PASS " + label + "\n");
    }

    function rejects(label, code, statement, args) {
        try {
            sql(statement, args);
        } catch (e) {
            // Shell versions expose the error number on the exception or its cause.
            const number = e.code || (e.cause && e.cause.code);
            const match = /MySQL Error ([0-9]+)/.exec(String(e));
            if (Number(number || (match && match[1])) !== code) {
                print("Unexpected exception: " + String(e) + " " + JSON.stringify(e) + "\n");
                throw e;
            }
            print("PASS " + label + " (MySQL " + code + ")\n");
            return;
        }
        throw new Error("Accepted invalid data: " + label);
    }

    function emptyTables() {
        return Number(sql("SELECT (SELECT COUNT(*) FROM account_balance) + " +
            "(SELECT COUNT(*) FROM transaction_detail)").fetchOne()[0]) === 0;
    }

    if (sql("SELECT DATABASE()").fetchOne()[0] !== "core_banking_test" || !emptyTables()) {
        throw new Error("Use core_banking_test migrated through V3 with empty business tables.");
    }

    assertTrue(Number(sql("SELECT COUNT(*) FROM information_schema.columns " +
        "WHERE table_schema=DATABASE() AND table_name='transaction_detail' " +
        "AND column_name='id' AND data_type='bigint' AND column_key='PRI' " +
        "AND extra='auto_increment'").fetchOne()[0]) === 1, "auto-increment BIGINT primary key");
    assertTrue(Number(sql("SELECT COUNT(*) FROM information_schema.statistics " +
        "WHERE table_schema=DATABASE() AND table_name='transaction_detail' " +
        "AND index_name='uk_transaction_id' AND non_unique=0 " +
        "AND column_name='transaction_id' AND sub_part IS NULL").fetchOne()[0]) === 1,
        "unique index on the caller's transaction ID");

    assertTrue(Number(sql("SELECT COUNT(*) FROM information_schema.check_constraints " +
        "WHERE constraint_schema=DATABASE() AND check_clause LIKE '%currency_code%'").fetchOne()[0]) === 0,
        "currency checks delegated to Java");

    const account = "INSERT INTO account_balance " +
        "(account_no,currency_code,account_status,balance_amount,updated_datetime) " +
        "VALUES (?, 'CNY', ?, ?, '2026-01-01 00:00:00.000001')";
    const transfer = "INSERT INTO transaction_detail " +
        "(transaction_id,transaction_type_code,channel_code,source_account_no," +
        "destination_account_no,currency_code,transaction_amount,transaction_note," +
        "transaction_datetime,posting_datetime,transaction_status,status_code) " +
        "VALUES (?, 'INTERNAL_TRANSFER', 'API', '0001', ?, ?, ?, '转账测试', " +
        "'2026-01-01 10:00:00.123456', ?, ?, ?)";
    const posted = "2026-01-01 10:00:00.126789";
    const success = ["TX-1", "0002", "CNY", "12.50", posted, "SUCCESS", null];
    const failed = ["TX-2", "missing", "CNY", "12.50", null, "FAILED", "ACCOUNT_UNAVAILABLE"];

    db.startTransaction();
    try {
        sql(account, ["0001", "ACTIVE", "100.00"]);
        sql(account, ["0002", "ACTIVE", "20.00"]);
        rejects("negative balance", 3819, account, ["0003", "ACTIVE", "-0.01"]);
        rejects("unknown account status", 3819, account, ["0003", "OTHER", "0.00"]);
        rejects("duplicate account", 1062, account, ["0001", "ACTIVE", "0.00"]);
        sql("SAVEPOINT before_posting");
        sql("SELECT account_no FROM account_balance WHERE account_no IN ('0001','0002') FOR UPDATE").fetchAll();
        sql(transfer, success);
        sql("UPDATE account_balance SET balance_amount = balance_amount - 12.50 WHERE account_no = '0001'");
        sql("UPDATE account_balance SET balance_amount = balance_amount + 12.50 WHERE account_no = '0002'");
        assertTrue(Number(sql("SELECT COUNT(*) FROM account_balance WHERE " +
            "(account_no='0001' AND balance_amount=87.50) OR " +
            "(account_no='0002' AND balance_amount=32.50)").fetchOne()[0]) === 2, "both balances");
        rejects("overdraft", 3819, "UPDATE account_balance SET balance_amount = -1 WHERE account_no='0001'");
        rejects("duplicate transaction", 1062, transfer, success);
        sql(transfer, ["tx-1"].concat(success.slice(1)));
        sql(transfer, failed);
        assertTrue(Number(sql("SELECT COUNT(*) FROM transaction_detail").fetchOne()[0]) === 3,
            "case-sensitive ID and rejection for missing account");
        assertTrue(Number(sql("SELECT COUNT(DISTINCT id) FROM transaction_detail WHERE id > 0")
            .fetchOne()[0]) === 3, "distinct generated keys for successful and failed transfers");
        assertTrue(Number(sql("SELECT COUNT(*) FROM transaction_detail WHERE transaction_id='TX-1' " +
            "AND MICROSECOND(posting_datetime)=126789 AND transaction_note='转账测试'").fetchOne()[0]) === 1,
            "microseconds and UTF-8");

        const invalid = [
            ["same account", "0001", "CNY", "1.00", posted, "SUCCESS", null],
            ["non-positive amount", "0002", "CNY", "0.00", posted, "SUCCESS", null],
            ["success without time", "0002", "CNY", "1.00", null, "SUCCESS", null],
            ["success with error", "0002", "CNY", "1.00", posted, "SUCCESS", "INSUFFICIENT_FUNDS"],
            ["failed without code", "0002", "CNY", "1.00", null, "FAILED", null],
            ["failed with time", "0002", "CNY", "1.00", posted, "FAILED", "INSUFFICIENT_FUNDS"],
            ["unknown outcome persisted", "0002", "CNY", "1.00", null, "FAILED", "RESULT_UNKNOWN"],
            ["unknown status", "0002", "CNY", "1.00", posted, "OTHER", null],
            ["posting before receipt", "0002", "CNY", "1.00", "2025-01-01 00:00:00", "SUCCESS", null]
        ];
        invalid.forEach(function (row) {
            rejects(row[0], 3819, transfer, ["TX-invalid"].concat(row.slice(1)));
        });
        sql("ROLLBACK TO SAVEPOINT before_posting");
        assertTrue(Number(sql("SELECT COUNT(*) FROM transaction_detail").fetchOne()[0]) === 0 &&
            Number(sql("SELECT COUNT(*) FROM account_balance WHERE " +
                "(account_no='0001' AND balance_amount=100.00) OR " +
                "(account_no='0002' AND balance_amount=20.00)").fetchOne()[0]) === 2,
            "rollback restores original balances and removes details");
    } finally {
        db.rollback();
    }
    assertTrue(emptyTables(), "no test data retained");
}

checkSchema(session);
