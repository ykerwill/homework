# ADR-0002 · Atomic posting and row locks

**Accepted · 23 December 2026** · [Architecture](../../ARCHITECTURE.md)

## Decision

Lock both accounts with `SELECT … FOR UPDATE` before checking funds. Commit the debit, credit and outcome together. Require exactly two updated rows.

## Rationale

Two CNY 80 payments could both pass an unlocked check against CNY 100. Holding the locks through commit makes the second payment see the first debit. Logical account references also let the service record a rejection for a missing account.

## Evidence

Of 1,000 concurrent CNY 1 debits against CNY 100, exactly 100 posted. All 1,001 balances reconciled.

[Posting SQL](../../src/main/resources/mapper/AccountBalanceMapper.xml) · [Concurrent debit test](../performance/functional-and-coverage.md)
