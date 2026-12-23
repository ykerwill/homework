# ADR-0003 · Transaction identity and retries

**Accepted · 23 December 2026** · [Architecture](../../ARCHITECTURE.md)

## Decision

Enforce a unique `transaction_id` in MySQL. Retry lock conflicts after rollback, up to three attempts in total. Check the primary after an uncertain commit.

## Rationale

Concurrent requests can both pass an initial lookup. The unique constraint decides which can commit. Comparing the stored instruction with the retry distinguishes a genuine replay from conflicting use of the ID.

## Evidence

During the worker reboot, 20 affected transfers required 22 additional HTTP attempts. None posted twice.

[Retry logic](../../src/main/java/com/abcbank/transaction/service/impl/TransferServiceImpl.java) · [Recovery tests](../performance/resilience-test-report.md)
