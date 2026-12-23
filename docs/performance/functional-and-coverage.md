# Functional tests and coverage

**23 December 2026 · JDK 21 · MySQL 8 · Redis**

## Local functional tests

**148 passed across 15 JUnit suites.** Zero failures, errors or skips. The full Maven run enabled both database and cache tests. Counts include parameterized invocations.

| Test level | Suites | Passed | Scope |
| --- | ---: | ---: | --- |
| Unit | 5 | 48 | Posting and retry rules, SQL error classification, UTC mapping, request IDs and access logs |
| Component | 3 | 56 | HTTP contract with mocked services (45), application context and configuration (11) |
| Integration | 6 | 37 | MySQL (29), Redis and recovery (7), end-to-end HTTP transfer (1) |
| Test tooling | 1 | 7 | Load plans, replay accounting and throughput calculations |

[JUnit results by suite](evidence/functional/suites.csv) · [Run the suite](../testing.md#integration-tests)

## Code coverage

**97.87% line coverage · 90.56% branch coverage** across 35 production classes.

<details>
<summary>Coverage counters and financial assertions</summary>

### Production code coverage

| Counter | Covered | Missed | Coverage |
| --- | ---: | ---: | ---: |
| Instructions | 2,497 | 59 | 97.69% |
| Branches | 259 | 27 | 90.56% |
| Lines | 596 | 13 | 97.87% |
| Methods | 176 | 3 | 98.32% |

### Financial controls

| Control | Exercise | Observed result |
| --- | --- | --- |
| Replay safety | Submit the same payment 20 times concurrently | One debit. A replay remains successful even after the available balance is exhausted. |
| Conflicting instructions | Race different amounts under one transaction ID | Only the winning amount posts. |
| Finality | Retry a rejection after the balance changes | The recorded rejection remains final. |
| Atomic posting | Force an incomplete balance update | Both the debit and the detail insertion roll back. |
| Currency and amount | Exercise mismatched currencies, frozen or missing accounts, overflow and fractional amounts | Invalid transfers leave funds unchanged. Two valid fractional transfers exhaust the intended amount exactly. |
| Contention | Compete for one payer and separately credit one account from 100 sources | No overdraft or lost credit. |
| Dependency faults | Hold a database lock and interrupt the cache connection | Transient lock contention is retried. The database serves account data during cache interruption. |

</details>

## Concurrent debit test

**ACK acceptance test.** On two replicas, 1,000 clients each tried to transfer CNY 1 from the same CNY 100 balance. Exactly 100 transfers posted and 900 were declined. The payer finished at zero and all 1,001 balances reconciled.

<details>
<summary>ACK acceptance results · R4</summary>

### Concurrent debit acceptance test

Across two ACK replicas, 1,000 clients simultaneously submitted transfers from one payer to distinct recipients. Each request used a unique transaction ID. The payer had CNY 100.00 available for CNY 1.00 transfers.

| Measure | Expected | Observed |
| --- | ---: | ---: |
| Successful postings | 100 | 100 |
| Insufficient funds | 900 | 900 |
| Payer closing balance | 0.00 | 0.00 |
| Total funds before and after, CNY | 100,100.00 | 100,100.00 |
| Invalid details, unresolved requests, negative balances and account differences | 0 | 0 |

The client performed zero retries. The audit matched each account against the observed outcomes as well as checking the aggregate balance. This catches a credit sent to the wrong recipient even when aggregate funds are conserved.

</details>

[Coverage by class](evidence/functional/coverage.csv) · [ACK audit](evidence/functional/race.txt)

This ACK exercise ran separately from the 148 local tests.
