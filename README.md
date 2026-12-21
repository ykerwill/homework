# 实时账户余额服务

本仓库处于数据库设计阶段。已提供 MySQL 建表脚本和约束检查，Java 服务、压测和云端部署尚未实现。

- [需求与验收用例](PRD.md)
- [Java 开发约定](DEVELOPMENT.md)
- [开发与评审契约](CONTRACT.md)
- [V1 建表 SQL](src/main/resources/db/migration/V1__create_account_balance_and_transaction_detail.sql)

## 数据模型

本地数据库名为 `core_banking`，目标版本为 MySQL 8.4 LTS，存储引擎为 InnoDB。两张表共用一个写入事务。V1 只创建表，数据库由部署环境指定。

| 表 | 主键与访问路径 | 数据约束 |
| --- | --- | --- |
| `account_balance` | `account_no VARCHAR(32)`，支持按账号查余额和锁定双方账户 | 一户一币，首版 CNY。余额不可为负。状态取 `ACTIVE`、`FROZEN` 或 `CLOSED`，仅正常账户参与入账 |
| `transaction_detail` | `transaction_id VARCHAR(64)`，用于幂等登记、回执查询和提交结果核实 | 一笔转账一行。金额大于零，两个账号不同。成功必须有入账时间且无错误码，失败必须有业务拒绝码且无入账时间 |

### 索引和事务

1. 首版只有两个主键索引。转账锁定按 `account_no IN (?, ?)` 查询，重放按 `transaction_id = ?` 查询。没有独立的流水列表接口，暂不为两侧账号、状态或时间增加二级索引。以后若引入按账户分页查流水，应依据实际筛选、排序与执行计划重新评估。
2. 交易 ID 主键阻止同一 ID 重复写入。主键冲突后必须回滚本次尝试，在事务外核对主库原记录和请求内容。原 ID 改金额应报冲突，不能直接视为成功。
3. 明细表不设账户外键。业务需要保存账号不存在时的 `FAILED / ACCOUNT_UNAVAILABLE`，以便原 ID 重放。服务必须在同一个事务中锁定并校验双方账户，成功明细和两行余额一起提交。仅靠 DDL 无法保证跨行资金守恒。
4. 使用 [`utf8mb4_0900_bin`](https://dev.mysql.com/doc/refman/8.4/en/charset-unicode-sets.html) 保留大小写差异。账号用字符串保留前导零。金额用 `DECIMAL(19,2)`，应用先校验文本精度，再用 `BigDecimal` 绑定，不能依赖数据库拒绝超出两位的小数。时间由服务端按 UTC 写入 `DATETIME(6)`。
5. 失败分支显式检查 `status_code IS NOT NULL`。只写 `status_code IN (...)` 时，空值可能使条件结果为 `UNKNOWN`，从而通过 [MySQL CHECK 约束](https://dev.mysql.com/doc/refman/8.4/en/create-table-check-constraints.html)。

### 本地验证记录

在 MySQL 8.0.46 严格模式下直接执行 V1，创建 2 张表、2 个主键和 13 个检查约束。以下为小样本检查，尚未在目标版本 8.4 上复测。

| 检查 | 结果 |
| --- | --- |
| `scripts/check-schema.js` | 21 项通过，覆盖幂等键唯一性、金额、账号、状态组合、时间、回滚等，结束后两表均为空 |
| `EXPLAIN` 锁定两个账户 | `range`，使用 `account_balance.PRIMARY` |
| `EXPLAIN` 按交易 ID 读取已有明细 | `const`，使用 `transaction_detail.PRIMARY` |

## 在隔离库检查 V1

使用独立的空库，开启 MySQL 严格模式。以下命令均从仓库根目录执行，密码由客户端提示输入。第一条命令使用 MySQL 命令行客户端，第二条使用 MySQL Shell 的 JavaScript 模式。

```sh
mysql -h localhost -P 3306 -u YOUR_USER -p --default-character-set=utf8mb4
```

在 MySQL 客户端逐条执行。若同名库已存在则先核实用途，避免重复初始化。

```sql
CREATE DATABASE core_banking CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
USE core_banking;
SOURCE src/main/resources/db/migration/V1__create_account_balance_and_transaction_detail.sql
```

退出客户端后运行 [约束检查](scripts/check-schema.js)。脚本只接受指定的两表空库，所有演示数据均在事务内回滚。已初始化的空库可以直接重复执行该命令。

```sh
mysqlsh --mysql --js -h localhost -P 3306 -u YOUR_USER --schema=core_banking --save-passwords=never -p --file=scripts/check-schema.js
```

上述流程仅验证 SQL，不登记 Flyway 版本。应用环境应使用独立的空库，由 Flyway 从 V1 开始管理迁移。仓库内的 PNG 为原题与早期讨论资料，当前事务顺序以 PRD 第 3.2 节为准。
