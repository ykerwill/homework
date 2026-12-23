# Transfer service architecture

**Java 21 · Spring Boot · MyBatis · MySQL · Redis · Alibaba Cloud ACK**

## System overview

The [API](openapi.yaml) moves CNY between existing accounts. Any service replica can accept a transfer, retrieve its receipt or read a balance. MySQL owns the financial records. Redis serves account summaries.

![Clients, transaction service, database and cache](docs/architecture/system-architecture.svg)

## Transaction processing

A CNY 12.50 transfer from A001 to B001 changes two rows in `account_balance` and creates one outcome in `transaction_detail`.

1. Lock both accounts and check their status, currency and available funds.
2. Record the outcome. A business rejection commits only the rejected instruction.
3. For an accepted transfer, debit A001 and credit B001. Commit only if both rows were updated.

[Posting sequence](docs/architecture/transfer-sequence.svg) · [Data model](docs/architecture/data-model.svg) · [ADR-0002 · Row locking](docs/adr/0002-transaction-consistency.md)

## Idempotency and retry

If the response is lost, the caller resubmits the same instruction with the original `transaction_id`. The unique index protects against duplicate posting across Pods.

| State in MySQL | Result |
| --- | --- |
| Matching instruction committed | Return the original receipt or rejection. |
| Same ID, different instruction | Return HTTP 409. |
| Previous attempt rolled back | The retry can post. |

When the outcome remains uncertain, return `9002`. The caller keeps the same ID.

[Retry sequence](docs/architecture/retry-sequence.svg) · [ADR-0003 · Transaction identity](docs/adr/0003-idempotency-and-retry.md)

## Balance queries

Use `/balance` to verify the transfer against the primary. The `/summary` endpoint caches account details for five seconds. After commit, the service invalidates both entries.

[Read paths](docs/architecture/cache-strategy.svg) · [ADR-0004 · Summary caching](docs/adr/0004-caching-strategy.md)

## Deployment and capacity

**Availability.** Two replicas run on separate ACK workers. During the [worker reboot](docs/performance/resilience-test-report.md), the surviving replica continued serving requests. All 60,000 measured transfers reconciled.

**Throughput.** The HPA scales from two to four replicas. With 15 connections per Pod, that gives a steady-state ceiling of 30 to 60 database connections. A hot beneficiary still serializes credits on one row. Check lock waits before adding replicas.

[ACK topology](docs/architecture/deployment-architecture.svg) · [ADR-0001 · Worker recovery](docs/adr/0001-aliyun-deployment.md) · [ADR-0005 · Pool sizing](docs/adr/0005-concurrency-and-performance.md) · [Performance tests](docs/performance/performance-test-report.md)
