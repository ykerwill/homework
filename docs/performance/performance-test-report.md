# Performance tests

**23 December 2026 · ACK Beijing · Two workers · RDS MySQL · Tair**

## Selected configuration

Two replicas, Java 21 virtual threads and 15 database connections per replica. Each row is a separate experiment.

| Test | Workload | Result |
| --- | --- | --- |
| Load | 128 clients for 30 s | 3,357 postings/s, P99 107.3 ms |
| Spike | 4 → 128 → 4 clients, 30 s at peak | 3,473 postings/s at peak. P99 returned from 67.2 to 17.0 ms. |
| Endurance | 50 mixed requests/s for 1 hour | 179,998 completed, 2 late slots skipped, zero application errors |

<details>
<summary>Load · Throughput and latency</summary>

### Combined load check

The combined run used 128 clients and 10,000 accounts on two replicas. It matched the thread comparison’s 30-second measurement window and workload.

| Virtual threads | Pool per replica | TPS | P50 ms | P95 ms | P99 ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| Disabled | 10 | 2,843 | 18.4 | 115.5 | 191.5 |
| Enabled | 10 | 3,014 | 23.1 | 91.0 | 126.2 |
| Enabled | 15 | 3,357 | 30.9 | 84.2 | 107.3 |

The combined run recorded 100,874 successful transfers, zero errors or timeouts, and a CNY 0.00 balance difference. Relative to the enabled 10-connection run, throughput rose 11.4%, median latency rose 7.8 ms and P99 fell 15.0%. This single matched check is reported separately from the original baseline and the repeatability study.

[Combined summary](evidence/combined/summary.csv) · [Metric windows](evidence/combined/windows.csv) · [Audit and run record](evidence/combined/runs.json)

</details>

<details>
<summary>Spike · Burst and recovery</summary>

### Burst and recovery

After a separate 30-second warm-up, four clients ran continuously. Another 124 joined for 30 seconds. Each client waited 12 ms between requests. All phases used the same 10,000 accounts, with one CNY per transfer. Stage assignment follows request start time. Rates divide postings by nominal stage duration.

| Stage | Clients | Seconds | Transfers | TPS | P50 ms | P95 ms | P99 ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Before burst | 4 | 60 | 14,966 | 249.4 | 3.553 | 4.811 | 16.703 |
| Burst | 128 | 30 | 104,184 | 3,472.8 | 24.783 | 40.671 | 67.199 |
| Recovery | 4 | 120 | 29,199 | 243.3 | 3.835 | 6.075 | 16.975 |

![Transfer throughput per second during the burst and recovery](charts/burst.svg)

At 74.61 seconds the two replicas had **30 active database connections and 79 waiters**. At 89.65 seconds the pool remained full with 53 waiting. The first sample after the burst at 104.68 seconds showed two active connections and no waiters. The database registered 772 additional row lock waits and 3.688 cumulative seconds of row wait time during the sampled window.

The interval crossing the end of the burst recorded a P95 of 118.27 ms as outstanding work completed. The first full interval after the transition ended 1.67 seconds later at 251 TPS and P95 of 4.48 ms. Across the full recovery phase, throughput reached 97.6% of its initial level, while P95 remained 26.3% above the initial value.

The 30-second burst ended at 11:46:19.544 UTC. The HPA requested four replicas at 11:46:22 UTC. Four replicas first appeared together in the metrics at 119.70 seconds. The HPA reduced the target to three at 11:51:37 and two at 11:52:37 UTC. The deployment returned to two ready replicas on the same two worker nodes. **The two original replicas handled the burst.** For similarly short bursts, size the initial replicas and connection budget for the expected load.

All 148,349 transfers posted without errors, timeouts or duplicate entries. Every balance reconciled and total funds remained CNY 1,000,000,000.00.

[Stage histograms summarized](evidence/spike/stages.csv) · [Per-second observations](evidence/spike/seconds.csv.gz) · [Pool and JVM samples](evidence/spike/runtime.csv) · [Database counters](evidence/spike/windows.csv) · [Scaling events](evidence/spike/scaling.txt) · [Audit](evidence/spike/runs.json)

</details>

<details>
<summary>Endurance · One-hour stability</summary>

### One-hour endurance test

The selected configuration served one continuous mixed workload from 10:38:12 to 11:38:12 UTC. A 60-second warm-up preceded measurement. The generator scheduled 50 requests/s with 128 available slots across 10,000 accounts. The service then remained idle for five minutes.

**179,998 requests completed successfully.** The scheduler skipped two late slots out of 180,000 planned, one balance read and one transfer. No slot was lost to in-flight saturation. There were zero application errors, timeouts, rejections or conflicts. Overall P95 was 4.835 ms, P99 was 11.719 ms and P99 measured from the scheduled start was 11.903 ms.

| Operation | Completed | P50 ms | P95 ms | P99 ms |
| --- | ---: | ---: | ---: | ---: |
| Transfer | 89,999 | 4.275 | 5.175 | 19.599 |
| Balance | 44,999 | 0.723 | 1.132 | 1.698 |
| Account summary | 45,000 | 1.195 | 1.873 | 6.839 |

#### Stability across the hour

Each cell below shows the range of three consecutive five-minute percentiles. The last quarter showed no sustained rise in transfer latency.

| Operation | First 15 min P95 ms | Last 15 min P95 ms | First 15 min P99 ms | Last 15 min P99 ms |
| --- | ---: | ---: | ---: | ---: |
| Transfer | 5.003–5.871 | 4.931–4.959 | 18.671–20.895 | 18.495–19.231 |
| Balance | 1.014–1.503 | 1.142–1.157 | 1.623–2.075 | 1.582–1.645 |
| Account summary | 1.708–2.669 | 1.669–1.682 | 6.191–8.047 | 6.759–7.475 |

Across both service JVMs, mean sampled heap use was 202.62 MiB in the first quarter and 202.54 MiB in the last. Neither original replica restarted. The reported GC live set remained at 110.54 MiB. Cumulative GC pauses increased by approximately 0.84 seconds across both processes. The final idle sample showed 191.22 MiB of used heap and zero active or waiting connections. No sampled pool timeout counter increased.

Of 239 in-window samples, 238 contained both service replicas. One omitted JVM metrics, so the aggregate export suppresses pool counter deltas for the full window. The generator used approximately 0.015 CPU cores on average. Its in-memory record of requests grew separately from the service heap.

All 89,999 postings matched persisted transaction details. Opening and closing balances totaled CNY 1,000,000,000.00. No account was negative, mismatched or unresolved.

[Run summary](evidence/endurance/summary.csv) · [Five-minute distributions](evidence/endurance/slices.csv) · [JVM and pool observations](evidence/endurance/runtime.csv) · [Containers](evidence/endurance/resources.csv) · [Audit](evidence/endurance/runs.json) · [Raw samples](evidence/endurance/metrics.ndjson.gz)

</details>

## Baseline and capacity

The original baseline used ten connections per replica. Doubling concurrency from 32 to 64 clients barely changed throughput, while P99 doubled from 31.8 to 63.2 ms. At 32 clients, concentrating 80% of transfers on one beneficiary reduced throughput by 85.5%.

<details>
<summary>Load · Concurrency, arrival rate and workload mix</summary>

### P1 · Concurrency and queueing

![Posting throughput by client count](charts/throughput.svg)

In the baseline, 128 clients was the highest level that met both latency targets across three matched runs. At 144 clients P95 exceeded 100 ms. The 200,000-request cap limited the duration of peak-load tests.

Initial 90-second runs reached 278, 1,090 and 1,909 TPS at 1, 4 and 8 users. All initial runs from 16 users up reached the request cap early. The comparisons below use matched 45-second windows, zero think time and a fixed two-replica deployment.

| Clients | Postings/s | P95 ms | P99 ms | Sampled peak pending | Mean pool acquisition ms |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 8 | 1,884 | 5.4 | 10.4 | 0 | 0.00 |
| 16 | 2,724 | 15.8 | 19.2 | 0 | 0.00 |
| 32 | 3,103 | 25.1 | 31.8 | 12 | 2.61 |
| 64 | 3,090 | 43.8 | 63.2 | 42 | 12.31 |
| 128 | 3,087 | 90.8 | 148.5 | 107 | 32.52 |
| 144 | 2,700 | 102.6 | 149.9 | 124 | 29.05 |
| 160 | 3,122 | 107.9 | 181.2 | 139 | 42.44 |
| 192 | 3,127 | 134.8 | 217.9 | 170 | 52.82 |
| 256 | 3,071 | 183.3 | 289.8 | 200 | 61.81 |

The 144-client point showed unusually frequent generator throttling. The 160- and 192-client runs independently crossed the P95 limit. At 256 clients both latency limits were exceeded. The exact boundary between 128 and 144 has not been resolved.

![P95 and P99 by client count](charts/latency.svg)

#### Separating client and service constraints

| Clients | 0.5-core generator TPS | 1-core generator TPS | 1-core P99 ms |
| ---: | ---: | ---: | ---: |
| 32 | 3,103 | 3,117 | 30.4 |
| 64 | 3,090 | 3,157 | 55.6 |
| 128 | 3,087 | 3,092 | 145.4 |

The 1-core control removed sampled generator throttling while throughput changed by at most 2.2%. At 128 clients the two pools still showed 20 active connections and 108 pending borrowers. Connection hold time stayed near 5.3 ms while acquisition delay rose steeply. This localizes the queue at database access. Distinguishing pool sizing from an underlying storage or SQL ceiling would require a separate controlled experiment.

### P2 · Fixed arrival rate

| Offered RPS | Runs × 300 s | Completed per run | Late slots per run | Worst P99 ms |
| ---: | ---: | --- | --- | ---: |
| 50 | 3 | 15,000 / 15,000 / 15,000 | 0 / 0 / 0 | 22.2 |
| 100 | 3 | 30,000 / 29,982 / 29,989 | 0 / 18 / 11 | 19.7 |
| 200 | 3 | 60,000 / 59,993 / 59,988 | 0 / 7 / 12 | 14.2 |
| 300 | 1 | 89,993 | 7 | 15.3 |
| 400 | 1 | 119,911 | 89 | 16.2 |
| 600 | 1 | 179,767 | 233 | 15.8 |

Only 50 RPS passed the three-run zero-miss rule. At 600 RPS, 99.87% of scheduled requests were sent. Every issued transfer succeeded. No slot was lost to the 128-request in-flight ceiling. Late scheduling varied across repeats even with low generator CPU. The misses preclude certifying higher exact arrival rates. A binary search for a server capacity limit would be misleading with this source of timing variation.

### P3–P4 · Read paths and mixed traffic

The business comparisons used 70 RPS, selected from the first clean 100 RPS run before repeatability was established. They are descriptive experiments. Each full-size read run completed 12,600 requests over 180 seconds.

| Working set | Endpoint | P95 ms | P99 ms | Pool acquisitions/s |
| ---: | --- | ---: | ---: | ---: |
| 10,000 | Balance | 1.08 | 4.19 | 70.8 |
| 10,000 | Summary | 1.58 | 3.12 | 68.4 |
| 100 | Balance | 1.2 | 12.2 | 70.8 |
| 100 | Summary | 1.4 | 1.9 | 16.4 |

With a five-second TTL and 10,000 randomly selected accounts, repeat access within the TTL was rare. Reducing the working set to 100 accounts for 90 seconds reduced summary-path connection acquisitions by approximately 77% relative to the direct path. Acquisition rates include background probes and serve as a proxy for database demand. No direct Redis hit ratio was collected. The small-set balance control missed two slots and experienced generator throttling, so its tail latency is a weak comparator.

| Mixed workload | Requests | P95 ms | P99 ms |
| --- | ---: | ---: | ---: |
| Transfer | 6,300 | 4.74 | 12.86 |
| Balance | 3,150 | 0.94 | 4.15 |
| Summary | 3,150 | 1.46 | 1.78 |

The aggregate mixed P99 was 5.9 ms. Reporting only this number would hide the slower transfer tail.

### P6 · Idempotent retries

| Configured replay | Requests | Replayed | Unique postings | Effective TPS | P99 ms |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 0% | 12,599 | 0 | 12,599 | 70.0 | 15.0 |
| 10% | 12,600 | 1,283 | 11,317 | 62.9 | 15.1 |
| 30% | 12,600 | 3,828 | 8,772 | 48.7 | 15.6 |

The 0% reference reuses the uniform P5 trial. At 30% replay, the database contained exactly 8,772 successful transfer rows before batch cleanup. Replayed requests generated no additional balance movements.

</details>

<details>
<summary>Stress and scaling · Hot accounts and HPA</summary>

### P5 · Hot accounts

At 70 RPS the four transfer patterns had similar P95 values of 4.6–4.8 ms. At 32 concurrent users the same change in account distribution had a large effect.

| Pattern | TPS | P99 ms | Mean connection hold ms | InnoDB row waits | Cumulative wait seconds |
| --- | ---: | ---: | ---: | ---: | ---: |
| Uniform | 3,208 | 28.8 | 5.14 | 486 | 1.44 |
| 20% to one beneficiary | 1,743 | 68.0 | 10.80 | 10,766 | 421.22 |
| 80% to one beneficiary | 465 | 116.6 | 42.37 | 11,133 | 556.39 |
| One payer | 374 | 114.8 | 52.89 | 11,219 | 564.93 |

Lock counters cover approximately 30 seconds inside each 45-second run. They are global to the shared instance. Concurrent waits accumulate across sessions and can exceed elapsed wall time. In the single-payer run the generator consumed just 0.06 core on average. The distribution control and the rising wait times point strongly to contention on the shared balance row.

![Posting rate by account distribution](charts/hotspot.svg)

![Cumulative row lock time by account distribution](charts/locks.svg)

### P7 · Horizontal scaling

The test HPA was restored to 2–4 replicas with a 65% CPU target. The first 600 RPS run started at four replicas following the policy change. Its results remain in the archive as P7-600. A second series started with two ready replicas to control for that transition.

| Experiment | Window | Replicas | Postings/s | P95 ms | P99 ms |
| --- | ---: | --- | ---: | ---: | ---: |
| V-600, fixed 600 RPS | 300 s | 2 | 599.2 | 4.1 | 15.8 |
| A-600, HPA at 600 RPS | 300 s | 2 | 595.5 | 4.4 | 19.0 |
| M-32, fixed 32 clients | 45 s | 2 | 3,103 | 25.1 | 31.8 |
| P7-32, initial scale-out | 45 s | 2 → 4 | 2,744 | 27.3 | 58.3 |
| A-32, repeated scale-out | 45 s | 2 → 4 | 2,964 | 25.6 | 47.5 |
| A-32-ready, same concurrency | 45 s | 4 | 3,274 | 27.0 | 32.5 |

The 600 RPS repeat missed 1,337 scheduled slots. CPU stayed below the target during the measured five minutes. A separate 32-client burst was necessary to trigger scaling within the request budget.

At 06:28:02 UTC two new Pods were created. Both became ready at 06:28:18, approximately two seconds before the timed burst ended. In the next run, the four success counters increased by 24,772, 24,747, 24,747 and 24,762 over the same 30-second interval. All replicas received traffic.

![CPU and replica observations during the repeat](charts/hpa.svg)

The highest sampled HPA reading was **198% of requested CPU**. Each replica requested 0.5 core. A single Pod peaked at 1.761 cores in the resource samples, 88.1% of its two-core limit. These measurements use different sampling windows. Neither measures whole-node utilization.

The [HPA event record](evidence/baseline/hpa-events.txt) shows the return to two replicas at 06:36:18 UTC. Both were ready at final inspection. The two-worker cluster, original demo monitoring and demo deployment remained in place. The test PodMonitor, temporary workers, calibration endpoint and discovery Service were removed.

At the same 32 clients, four ready replicas delivered 5.5% more TPS than M-32. Sampled peak pool waiters fell from 12 to zero, while mean connection hold time rose from 5.24 to 7.36 ms. Scaling also doubled the aggregate pool ceiling to 40 connections. The small gain at one concurrency level does not establish a four-replica capacity ceiling. Longer post-scale runs and higher concurrency would be needed.

</details>

## Tuning and evidence

<details>
<summary>Configuration trials · Pool size and virtual threads</summary>

### Connection pool study

**Selected 15 connections per replica.** This pool size delivered the highest throughput at 32 clients. At 128 clients it improved throughput by 11.5% over a pool of 10, with P95 below 94 ms in both trials. [Combined load check](#combined-load-check)

For a workload that prioritizes peak posting rate at 128 clients, 20 connections delivered 3,655 TPS, 5.4% more than 15. The highest P95 was 97.9 ms against the 100 ms target. At 32 clients, 15 and 20 delivered comparable throughput.

![Posting throughput for four connection pool sizes](charts/pool-throughput.svg)

#### Results

TPS is the sum of successful postings divided by combined elapsed time across both trials. Latency columns show the higher of the two independently measured percentiles. Each sample includes new transfers between uniformly selected accounts.

| Clients | Connections per replica | Total pool ceiling | Confirmed postings | TPS | Higher P95 (ms) | Higher P99 (ms) |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 32 | 5 | 10 | 211,400 | 2,348 | 27.4 | 40.1 |
| 32 | 10 | 20 | 286,459 | 3,182 | 24.7 | 29.3 |
| 32 | 15 | 30 | 307,590 | 3,416 | 26.3 | 30.6 |
| 32 | 20 | 40 | 304,881 | 3,384 | 27.5 | 31.7 |
| 128 | 5 | 10 | 210,746 | 2,338 | 117.1 | 189.4 |
| 128 | 10 | 20 | 280,177 | 3,110 | 90.4 | 143.6 |
| 128 | 15 | 30 | 312,436 | 3,468 | 93.4 | 139.1 |
| 128 | 20 | 40 | 329,224 | 3,655 | 97.9 | 136.7 |

#### Where the time went

At 128 clients, each trial kept the database pools busy. The ranges below give the two run-level means from HikariCP timer deltas within each measurement window. Peak waiters are the largest sampled sum across both replicas.

| Connections per replica | Acquisition (ms) | Connection held (ms) | Peak waiters |
| ---: | ---: | ---: | ---: |
| 5 | 48.87–48.98 | 3.40–3.42 | 118 |
| 10 | 33.00–33.04 | 5.36–5.37 | 108 |
| 15 | 26.00–27.02 | 7.31–7.46 | 98 |
| 20 | 21.37–21.64 | 9.18–9.29 | 88 |

A larger pool reduced the time spent waiting for a connection. It also increased the time that each transaction occupied a connection. Moving from 10 to 20 doubled the number of available connections and increased throughput by 17.5% at 128 clients. Moving from 15 to 20 raised the total pool ceiling by one third for a further 5.4% throughput gain. The 15-connection setting preserves more P95 headroom and uses 30 connections across two replicas, or 60 at the configured four-replica HPA maximum.

#### Experimental design

- Only the pool limit changed. Each of the two workers hosted one service replica.
- Each pool size was tested twice at 32 and 128 clients, reversing the order for the second round.
- Each trial measured 45 seconds of continuous transfers after a 45-second warm-up.
- Clients transferred CNY 1.00 between 10,000 accounts using a unique ID for each transfer.

#### Reconciliation and evidence

All 16 measured trials reconciled. **2,242,913 completed transfers matched 2,242,913 successful detail rows.** There were zero errors, timeouts, unexpected rejections, missing details, negative balances or account mismatches. The difference between opening and closing funds was CNY 0.00 in every trial. After cleanup the final SQL check found zero accounts and zero transaction details in the test schema.

[Run summary](evidence/connection-pool/summary.csv) · [Interval data](evidence/connection-pool/seconds.csv.gz) · [Connection and database counters](evidence/connection-pool/windows.csv) · [Resource samples](evidence/connection-pool/resources.csv) · [Trial plans and audits](evidence/connection-pool/runs.json) · [Raw snapshots](evidence/connection-pool/metrics.ndjson.gz)

### Java 21 virtual threads · Short comparison

Two replicas served 128 clients across 10,000 accounts. Both trials used 10 connections per replica and a 30-second measurement window. Only the service thread model changed.

| Service setting | Unique postings | TPS | P50 ms | P95 ms | P99 ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| Disabled | 85,426 | 2,843 | 18.4 | 115.5 | 191.5 |
| Enabled | 90,668 | 3,014 | 23.1 | 91.0 | 126.2 |

In this comparison, virtual threads increased throughput by 6.0% and reduced P99 by 34.1%. Median latency rose by 4.8 ms. All 176,094 postings reconciled. The baseline totals exclude these runs.

[Comparison data](evidence/virtual-threads/summary.csv) · [Metric windows](evidence/virtual-threads/windows.csv) · [Run records](evidence/virtual-threads/runs.json)

</details>

<details>
<summary>Method · Environment, generator calibration and audits</summary>

### Environment and measurement

| Component | Configuration |
| --- | --- |
| Cluster | Two existing ACK workers, 4 vCPU and 8 GiB each. One baseline transaction replica per node |
| Service | Two replicas, each limited to 2 CPU cores, 768 MiB of memory and 10 database connections |
| Storage | RDS MySQL 8.0 and Tair with synthetic accounts |
| Client | Separate load generator Pod with 0.5 CPU core. The C-series control used 1 core |
| Observation | Micrometer, MySQL counters and Kubernetes resource metrics |
| Scope | Two replicas throughout the capacity tests. Scaling was measured separately |

Each trial measured a fresh batch after a 30-second warm-up. The standard workload moved CNY 1 between 10,000 accounts. Reported rates exclude warm-up and reconciliation.

The client measured request latency from HTTP dispatch through body parsing and classification. HdrHistogram recorded individual observations. RPS counts completed requests. TPS counts first successful postings confirmed against database detail rows. Both use elapsed time including final in-flight completions. A replay contributes one completion and zero new postings. Each run has its own percentiles.

The engineering targets for uniform transfers were P95 ≤ 100 ms, P99 ≤ 250 ms, technical errors ≤ 0.1%, no unexpected rejections, and clean reconciliation. Strict fixed-rate acceptance additionally required zero missed slots for three full five-minute runs. These targets were selected for this exercise.

### P0 · Generator calibration

A separate internal responder consumed the transfer body and returned a fixed success payload. The client used the same HTTP and JSON stack. The responder had no database credentials. These calls generated no ledger entries.

| Planned RPS | Completed in 60 s | Late slots | P99 ms |
| ---: | ---: | ---: | ---: |
| 100 | 5,992 | 8 | 28.9 |
| 250 | 15,000 | 0 | 0.5 |
| 500 | 29,992 | 8 | 0.5 |
| 1,000 | 59,981 | 19 | 0.5 |
| 1,500 | 87,752 | 2,248 | 47.9 |

At 1,500 RPS the fixed-rate path missed 2.50% of slots. Scheduled workers skip overdue slots instead of issuing a catch-up burst. Closed-loop clients send the next request after a response and have no scheduler slots. The two models measure different constraints.

### Financial integrity and operational checks

Each batch used new account and transaction prefixes. The ledger reconstructed expected balances from the submitted transfer identities and persisted outcomes, checked each account, and compared opening and closing totals. It checked source, destination, amount, currency, response agreement, missing and unexpected details, and negative balances. The audit result was recorded before scoped deletion.

| Gate across business trials | Observed |
| --- | ---: |
| Completed, reconciled batches | 54 / 54 |
| Technical errors, HTTP timeouts, conflicting replies | 0 |
| Business rejections, unresolved transfers, invalid details | 0 |
| Mismatched accounts or negative balances | 0 |
| Absolute balance difference in every batch | CNY 0.00 |
| Scheduled slots skipped due to late dispatch | 3,248 |
| Scheduled slots skipped due to all in-flight permits being used | 0 |
| Remaining test accounts and transaction details, verified by final SQL counts | 0 / 0 |

The results cover these workloads only. They do not test crash recovery or prove correctness under every possible failure.

### Interpretation

1. Use 32 simultaneous senders as the reference operating point for the uniform workload. At 128 clients throughput was similar and tail latency was significantly higher.
2. The [connection pool study](#connection-pool-study) compares four pool settings under matched workloads.
3. Use the concentrated-account trials when planning for merchant settlement. Account distribution materially changed posting throughput at the same concurrency.

### Measurement sources

Each `runs.json` contains plans, totals and audit results. The corresponding `seconds.csv.gz` contains the one-second samples, keyed by run name.

- [Run summary](evidence/baseline/summary.csv), [per-endpoint distributions](evidence/baseline/endpoints.csv), [interval statistics](evidence/baseline/seconds.csv.gz) and [plans, timings and audit results](evidence/baseline/runs.json). P0 captured the job start only. Subsequent runs also record the exact measured start in UTC. Warm-up uses separate test accounts.
- [Metric windows](evidence/baseline/windows.csv), [raw numeric snapshots](evidence/baseline/metrics.ndjson.gz), [Kubernetes resource samples](evidence/baseline/resources.csv), [HPA status](evidence/baseline/hpa.csv) and [Pod readiness observations](evidence/baseline/readiness.csv). Cumulative counters are differenced between the first and last observations inside each measured window. Pool deltas are omitted when the sampled Pod set changes. Gauge peaks are sampled lower bounds.
- The ARMS collector recognized the test PodMonitor and established connections. Per-Pod Micrometer snapshots, timestamped Kubernetes samples and global InnoDB counters on the shared instance supplied the measurements. The in-cluster generator recorded each completed run.
- Service image SHA-256 `28a6e99d230346785c60afbc91399306f74658e20d4fcf845d77df6a7c8c98fa`. Console base SHA-256 `5627a168123b3f1d119cbc1f794c972509e4b92fb0790132c94fd0ae87c8b6b2`. Business-test JAR SHA-256 `072c0dfc5d5545fa6c2d563a6d10175e4984a469e028772226ca57749dd2b769`.
- [Execution instructions](../testing.md#performance-console). Supplemental trials use M for matched windows, V for rate verification, R for repeated account access, H for high-contention tests, C for the generator CPU control and A for the autoscaling repeat.

</details>
