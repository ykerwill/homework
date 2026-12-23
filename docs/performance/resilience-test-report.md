# Resilience tests

**23 December 2026 · ACK Beijing · Two workers · RDS MySQL**

## Service recovery

All 60,000 measured transfers completed during the worker reboot, including 20 recovered by retry. Clients resumed normal service before both endpoints were ready.

| Fault | Load | Affected transfers recovered | Redundancy restored |
| --- | --- | --- | --- |
| R2 · Graceful Pod replacement | One paced client | No retry needed | New Pod ready 11 s after creation |
| R5 · JVM killed | 200/s | 1 of 1 in paced traffic, plus the separate locked request | Pod ready 13 s after exit |
| R6 · Worker forced restart | 100/s | 20 of 20 | Two ready endpoints about 73 s after submission |

Each row uses its own observed start event and workload. For R6, client recovery preceded full redundancy by roughly 49 seconds. The surviving worker carried the measured load during that interval.

<details>
<summary>Pod replacement · R2</summary>

### R2 · Pod replacement under continuous transfers

A single client used the Kubernetes ClusterIP service, waited 40 ms between confirmed operations and cycled through the 64 accounts. It could retry transient failures up to three times using the same transaction ID. A per-replica counter identified the Pod that had processed the first 100 transfers. Kubernetes received a standard deletion request for that Pod, allowing graceful termination. The second replica remained ready.

| Time | Event |
| --- | --- |
| 09:57:37.983 | Traffic started |
| 09:57:42.919 | The selected replica had processed 100 transfers |
| 09:57:47.638 | The test operator issued the Pod deletion |
| 09:57:49 | Kubernetes created the replacement |
| 09:57:57.911 | The client reached 400 confirmations while the replacement was starting |
| 09:58:00 | The replacement reached Ready |
| 09:59:38.077 | The client finished 2,533 operations and verified the first receipt again |

The longest observed interval between confirmations was **450 ms**, including client pacing. No client retry was needed in this experiment. The additional replay of the first ID returned the original receipt and did not create another posting. The 11-second readiness interval measures replacement startup, not an application outage.

</details>

<details>
<summary>Abrupt JVM exit · R5</summary>

### R5 · Abrupt JVM termination under load

**All 36,000 measured transfers were confirmed.** One first attempt lost its connection and succeeded on retry with the same transaction ID. The generator remained on the other worker. Each of 180 one-second scheduling buckets contained 200 confirmed operations.

We terminated the JVM with SIGKILL while a transfer was waiting for a database lock. Kubernetes restarted the container in the same Pod.

| UTC | Observation |
| --- | --- |
| 12:28:37.319 | Warm-up began. Of 6,000 slots, 5,935 were dispatched and 65 skipped at the in-flight cap. |
| 12:29:07.318 | The 180-second measurement began through ClusterIP at 200 transfers/s, with 64 in-flight slots. |
| 12:30:11.129 | A separate request targeted the selected replica while the probe held the beneficiary row lock. |
| 12:30:13.000 | The container exited with code 137 and restarted within the same recorded second. |
| 12:30:13.092 | The client observed a connection failure for one paced transfer and for the separate locked request. |
| 12:30:13.251 | The locked request had zero persisted details before resubmission and one afterward. The surviving replica returned an identical receipt on replay. |
| 12:30:26.000 | The original Pod returned to Ready, 13 seconds after termination. |
| 12:32:07.700 | All 10,000 account balances and 41,936 postings reconciled. |

The first-attempt success rate for measured traffic was 35,999/36,000 (99.9972%). The longest gap between paced confirmations across warm-up and measurement was 59.265 ms. In the second containing termination, P95 was 9.497 ms and P99 was 23.727 ms, measured from scheduled dispatch through final confirmation. The separate lock probe used the same ID across bounded lock failures until the connection broke. It tested interruption before posting. Its single successful posting and the warm-up transfers are included only in the audit total.

![Per-second P95 and P99 during JVM recovery](charts/jvm-recovery.svg)

The shaded interval covers the container restart through Pod readiness. Each point groups transfers by scheduled second and includes any client retry delay.

[Client trace](evidence/resilience/crash.txt) · [Container status](evidence/resilience/crash-status.json) · [One-second distributions](evidence/resilience/crash-seconds.csv) · [Traffic probe](../../src/test/java/com/abcbank/transaction/performance/FaultTraffic.java)

</details>

<details>
<summary>Worker reboot · R6</summary>

### R6 · Forced reboot of one ACK worker

**All 60,000 measured transfers were confirmed.** The service continued posting through the surviving replica. Twenty transfers timed out on their first attempt. Eighteen succeeded on the second attempt and two on the third, using the original transaction ID each time. No transfer required a replay after the run.

#### Workload and fault boundary

The ACK node pool had two 4-vCPU, 8-GiB workers and node auto-repair was disabled. Each hosted one transaction replica with virtual threads and a pool of 15 connections. The runner stayed on the surviving worker and sent one-yuan transfers through ClusterIP at 100/s, with 128 in-flight slots and up to four attempts per logical transfer. It also probed each Pod's readiness directly once per second. These observations remained available while the monitoring collector on the rebooted worker restarted.

A 30-second warm-up preceded the 600-second measurement. The operator submitted one forced ECS restart without draining the target. Console response time moved submission from planned second 60 to measured second 125.3. No worker was added or replaced. The target's boot ID changed and Kubernetes recorded a reboot. The other worker retained its boot ID. The node watch did not observe a NotReady transition.

#### Recovery timeline

| UTC | Evidence |
| --- | --- |
| 12:54:00.696 | Measurement began after 3,000 successful warm-up transfers. |
| 12:56:05.995 | The console client initiated the restart action. This timestamp anchors the estimates below. |
| 12:56:09.498 | The target's first failed readiness check timed out. The surviving replica continued to return HTTP 200. |
| 12:56:09.920 | The first transfer timeout reached the client. |
| 12:56:26 | The EndpointSlice change left only the survivor available. |
| 12:56:27 | Kubernetes recorded the worker reboot. Terway could not initially allocate the Pod network while its local socket was unavailable. |
| 12:56:29.696 | All 20 affected transfers had recovered. The runner had confirmed all 17,900 operations due so far, including warm-up. |
| 12:57:12 | Network allocation succeeded and the target container started. |
| 12:57:17.803 | The direct readiness probe received HTTP 200 again after 69 consecutive failed checks. |
| 12:57:19 | Kubernetes marked the Pod Ready and both service endpoints were ready again. |
| 13:04:01.206 | The database audit confirmed 63,000 postings and zero account differences. |

![Confirmed transactions and direct Pod readiness during the Worker restart](charts/worker-recovery.svg)

The service had **one ready endpoint for 53 seconds**. Full redundancy returned about **73 seconds after the restart request**. Client confirmations continued throughout. The longest gap between paced confirmations, including warm-up, was 94.351 ms. No measured second had fewer than 98 confirmations.

#### Transaction results

| Metric | Result |
| --- | ---: |
| Planned / dispatched / confirmed | 60,000 / 60,000 / 60,000 |
| First-attempt successes | 59,980 (99.9667%) |
| Additional HTTP attempts | 22 |
| Timeouts across all attempts | 20 connection, 2 request |
| Recovered logical transfers | 20 of 20 |
| Scheduled slots missed | 0 |
| Unresolved or duplicate postings | 0 |

| Elapsed seconds | Confirmations in interval | First failures by scheduled second | Highest one-second P95 / P99 (ms) |
| --- | ---: | ---: | ---: |
| 0–124 | 12,500 | 0 | 6.521 / 26.642 |
| 125–149 | 2,500 | 20 | 5.346 / 1,553.878 |
| 150–198 | 4,900 | 0 | 4.856 / 17.920 |
| 199–599 | 40,100 | 0 | 17.178 / 320.770 |

The chart counts confirmations as they arrived. The percentiles group requests by scheduled second and include retries through final confirmation. During failover, the P99 spike shows the cost paid by a small number of clients even while throughput stayed near 100/s. The audit includes the 3,000 warm-up transfers. An independent database check after cleanup returned zero test accounts and zero transaction details.

[Client trace](evidence/resilience/node.txt) · [Per-second results](evidence/resilience/node-seconds.csv) · [Boot ID comparisons](evidence/resilience/node-boots.txt) · [Node events](evidence/resilience/node-events.txt) · [Pod events](evidence/resilience/node-pod-events.txt) · [Replica status](evidence/resilience/node-pods.json) · [Endpoint watch](evidence/resilience/node-endpoints.txt) · [Cleanup check](evidence/resilience/node-counts.txt)

</details>

## Transaction and dependency failures

After lock retries expired, both balances remained unchanged. Reusing the original ID after releasing the lock succeeded. During Redis interruption, the transfer posted once and a replay returned the same receipt.

<details>
<summary>Lock conflicts, timeouts and replay · R1</summary>

### R1 · Retry and transaction interruption

| Case | Injection | Observed result | Verdict |
| --- | --- | --- | --- |
| Transient lock contention | Hold the payer row until the application retry counter increments, then release it | One retry, success code 0000, one posting | Pass |
| Retry exhaustion | Retain the row lock across all three attempts | Two retries, HTTP 503 with code 9001. Neither account changed and no detail row existed. After release, the same request succeeded on the other replica | Pass |
| Lost client acknowledgement | Impose a 250 ms client deadline while the payer row is locked | At timeout there was no committed row. After unlocking, the original transaction committed before resubmission. The other replica returned an identical receipt for the same ID | Pass |
| Conflicting request | Change the amount from 1.00 to 2.00 while retaining the ID | HTTP 409 with code 1003. Original posting preserved | Pass |
| Concurrent duplicate delivery | Release 16 callers together, eight per replica, using one transfer ID | 16 identical successful receipts and one database posting | Pass |

The lock test measured the change in the selected replica's Micrometer retry counter. The timeout test checked committed state through a separate database connection, then queried the stored receipt before replay. It compared the full receipt, including timestamps.

</details>

<details>
<summary>Redis outage and recovery · R3</summary>

### R3 · Redis disconnection and recovery

We disconnected one test Pod from Redis and blocked reconnection. The probe called the application services directly. Redis remained available to other clients.

| UTC | Observation |
| --- | --- |
| 11:49:19.436 | The payer summary was present in Redis at CNY 100.00. |
| 11:49:20.068 | With Redis unreachable, a CNY 1.00 transfer committed. The payer balance and both summaries read CNY 99.00 and 101.00 as appropriate. |
| 11:49:28.723 | The proxy had blocked Redis for 6.782 s, exceeding the five-second TTL. Connectivity returned 2.308 s after reopening. The expired key was absent, then a fresh summary populated it with CNY 99.00. |
| 11:49:28.796 | Repeating the original request returned the identical receipt. The audit found exactly one posting. |

</details>

## Financial reconciliation

All five fault scenarios reconciled. The audit also includes the separate [concurrent debit test](functional-and-coverage.md#concurrent-debit-test) recorded as R4.

<details>
<summary>Test conditions, batch totals and evidence</summary>

### Test conditions

R1 and R2 ran on two replicas on separate workers. Each test started with CNY 640,000 across 64 accounts.

The pass criteria were a replacement reaching Ready, a confirmed result for each logical transfer, at most one posting per transaction ID, unchanged balances when retries were exhausted, and agreement between expected and persisted account balances. All observations below use UTC.

### Ledger reconciliation

| Batch | Posted | Opening CNY | Closing CNY | Difference | Unresolved | Account mismatches |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Retry and replay | 4 | 640,000.00 | 640,000.00 | 0.00 | 0 | 0 |
| Pod replacement | 2,533 | 640,000.00 | 640,000.00 | 0.00 | 0 | 0 |
| Redis interruption | 1 | 200.00 | 200.00 | 0.00 | 0 | 0 |
| Balance exhaustion | 100 | 100,100.00 | 100,100.00 | 0.00 | 0 | 0 |
| JVM termination | 41,936 | 1,000,000,000.00 | 1,000,000,000.00 | 0.00 | 0 | 0 |
| Worker reboot | 63,000 | 1,000,000,000.00 | 1,000,000,000.00 | 0.00 | 0 | 0 |

The audit checked transaction IDs, payer, beneficiary, amount, currency and outcome, then reconstructed the expected balance of every account. All six batches had zero invalid details and zero negative balances. Scoped cleanup followed each passing audit.

### Evidence

[Retry observations](evidence/resilience/retry.txt) · [Traffic progress](evidence/resilience/traffic.txt) · [Kubernetes timestamps](evidence/resilience/pods.txt) · [Final SQL counts](evidence/resilience/database.txt) · [Probe source](../../src/test/java/com/abcbank/transaction/performance/RecoveryProbe.java) · [Execution instructions](../testing.md#performance-console)

[Redis observations](evidence/resilience/redis.txt) · [Concurrent debit audit](evidence/functional/race.txt) · [Final test database counts](evidence/resilience/final-counts.txt)

</details>
