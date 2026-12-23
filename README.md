# Real-time account balance service

Java 21 service for same-bank CNY transfers. MySQL commits both balances and the transaction outcome together. A client that loses its response can retry through any replica with the original transaction ID.

## Deliverables

| Deliverable | Highlights |
| --- | --- |
| [Source code](src/main/java/com/abcbank/transaction/) | [Transfer processing](src/main/java/com/abcbank/transaction/service/impl/TransferPostingServiceImpl.java) · [Database schema](src/main/resources/db/migration/) · [Tests](src/test/java/com/abcbank/transaction/) |
| [Kubernetes deployment manifests](deploy/k8s/) | [Deployment](deploy/k8s/deployment.yaml) · [Service](deploy/k8s/service.yaml) · [Autoscaling](deploy/k8s/hpa.yaml) · [Deployment guide](deploy/README.md) |
| [Test coverage report](docs/performance/functional-and-coverage.md#code-coverage) | 148 tests passed across 15 suites. Line coverage reached 97.87% and branch coverage reached 90.56%. |
| [Resilience test results](docs/performance/resilience-test-report.md) | All 60,000 transfers were confirmed during a worker reboot, including 20 recovered on retry. |
| [Performance test results](docs/performance/performance-test-report.md) | Two Pods sustained 3,357 postings/s over 30 seconds with 128 clients. P99 latency was 107.3 ms. |
| [Documentation](ARCHITECTURE.md) | [Run locally](#run-locally) · [API specification](openapi.yaml) · [Architecture diagrams](docs/architecture/) · [Design decisions](docs/adr/) · [Test guide](docs/testing.md) |

![Transaction service, MySQL and Redis](docs/architecture/system-architecture.svg)

[Concurrent debit test](docs/performance/functional-and-coverage.md#concurrent-debit-test) · 1,000 requests competed for CNY 100. Exactly 100 one-yuan debits posted.

## Run locally

Use JDK 21, Maven 3.9, MySQL 8 and Redis on localhost. Use synthetic data only. The API listens on loopback without authentication. Run PowerShell 7 from the repository root.

Create the schema once. Grant the service account migration and read/write access.

```sql
CREATE DATABASE core_banking CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
```

```powershell
mvn -version
mvn -B verify
if ($LASTEXITCODE) { throw 'Build failed' }
```

```powershell
$env:SPRING_DATASOURCE_USERNAME = Read-Host 'MySQL user'
$env:SPRING_DATASOURCE_PASSWORD = Read-Host 'MySQL password' -MaskInput
java -jar target/transaction-service-0.1.0.jar
```

Flyway creates the tables. In another terminal, check that [readiness](http://127.0.0.1:8080/actuator/health/readiness) returns `UP`. For a MySQL-only demo, set `$env:TRANSACTION_CACHE_TTL = '0s'` before starting Java.

## Try a transfer

<details>
<summary>Submit CNY 12.50 twice and verify a single debit</summary>

Insert the fixtures once in the fresh database.

```sql
INSERT INTO core_banking.account_balance
    (account_no, currency_code, account_status, balance_amount, updated_datetime)
VALUES ('A001', 'CNY', 'ACTIVE', 100.00, UTC_TIMESTAMP(6)),
       ('B001', 'CNY', 'ACTIVE',  20.00, UTC_TIMESTAMP(6));
```

```powershell
$base = 'http://127.0.0.1:8080/api/v1'
$body = @{
    transaction_id = 'TX-0001'
    source_account_no = 'A001'
    destination_account_no = 'B001'
    currency_code = 'CNY'
    transaction_amount = '12.50'
} | ConvertTo-Json
1..2 | ForEach-Object {
    Invoke-RestMethod "$base/transfers" -Method Post -ContentType 'application/json' -Body $body
}
Invoke-RestMethod "$base/transfers/TX-0001"
Invoke-RestMethod "$base/accounts/A001/balance"
Invoke-RestMethod "$base/accounts/B001/balance"
Invoke-RestMethod "$base/accounts/B001/summary"
```

Expect three matching `0000` receipts. The balances should be CNY 87.50 and 32.50. Use `/balance` for verification. The summary endpoint can serve a cached value.

</details>
