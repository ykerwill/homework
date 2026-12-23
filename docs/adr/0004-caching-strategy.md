# ADR-0004 · Account summary caching

**Accepted · 23 December 2026** · [Architecture](../../ARCHITECTURE.md)

## Decision

Read `/balance` from the MySQL primary. Cache `/summary` in Redis for five seconds and invalidate both accounts after commit.

## Rationale

Clients verifying a payment need the committed balance. Repeated dashboard queries can reuse a summary. Posting always checks funds under database locks, so a cache outage leaves the write path available.

## Evidence

With 100 active accounts, the summary path cut database connection acquisitions from 70.8 to 16.4 per second. Uniform reads across 10,000 accounts showed little reuse.

[Read measurements](../performance/evidence/baseline/windows.csv) · [Redis recovery](../performance/resilience-test-report.md)
