# Test guide

| Stage | What to check | Evidence |
| --- | --- | --- |
| 1. Local functional tests | Unit, component, integration and test tooling | [148 passed, 90.56% branch coverage](performance/functional-and-coverage.md) |
| 2. Deployment smoke test | Transfer, replay, read and reconcile | [Two ACK batches](#ack-smoke-test) |
| 3. Performance | Load, spike, endurance, stress and scaling | [Performance tests](performance/performance-test-report.md) |
| 4. Resilience | Recover from transaction, cache, Pod and worker failures | [Five fault scenarios](performance/resilience-test-report.md) |

## Local functional tests

Use JDK 21, Maven 3.9 and PowerShell 7 at the repository root.

### Unit and component tests

Run `mvn -B verify` with both integration flags unset. This also checks the load generator.

### Integration tests

For the full suite, use a dedicated local MySQL schema and Redis DB 15 on ports 3306 and 6379.

```sql
CREATE DATABASE core_banking_test CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
```

```powershell
$env:SPRING_DATASOURCE_USERNAME = Read-Host 'Test database user'
$env:SPRING_DATASOURCE_PASSWORD = Read-Host 'Test database password' -MaskInput
$env:BALANCE_MYSQL_TEST = 'true'
$env:BALANCE_REDIS_TEST = 'true'
$env:SPRING_DATA_REDIS_TIMEOUT = '2s'
mvn -B verify
```

<details>
<summary>Check replay, conflicting instructions and insufficient funds</summary>

Run the [sample transfer](../README.md#try-a-transfer) first. Reuse the same terminal.

```powershell
function Submit-TestTransfer([string]$json) {
    $reply = Invoke-RestMethod "$base/transfers" -Method Post -ContentType 'application/json' `
        -Body $json -SkipHttpErrorCheck -StatusCodeVariable http
    "$http $($reply.status_code)"
}
Submit-TestTransfer $body
Submit-TestTransfer ($body.Replace('12.50','13.50'))
$declined = $body.Replace('TX-0001','TX-0002').Replace('12.50','200.00')
Submit-TestTransfer $declined
Submit-TestTransfer $declined
Invoke-RestMethod "$base/transfers/TX-0002"
```

Expect `200/0000`, `409/1003` and two `200/2002` responses. The receipt lookup returns `2002`. Verify balances of CNY 87.50 and 32.50 and one row per ID.

```sql
SELECT transaction_id, transaction_status
FROM core_banking.transaction_detail
WHERE transaction_id IN ('TX-0001', 'TX-0002')
ORDER BY transaction_id;
```

</details>

## ACK smoke test

Use the [Performance Console](#performance-console) after deployment. The Beijing run used two workers on 23 December 2026. Each 10-second run used three users, a one-second ramp, 150 ms sleep and closed-loop traffic. Each phase started with 100 accounts holding CNY 1,000 each. Transfers moved CNY 10.

| Scenario | Seed | Warm-up | Hot / replay | Requests | Postings | Replays | Reads | Difference |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Transfers | 42 | 3 s | 10% / 20% | 182 | 141 | 41 | 0 | CNY 0.00 |
| Mixed | 43 | 2 s | 0% / 0% | 186 | 92 | 0 | 94 | CNY 0.00 |

Both batches closed at CNY 100,000. Every account reconciled. No transaction remained unresolved. The generator removes reconciled fixtures and retains failed batches for investigation.

## Performance Console

### Local setup

In a fresh terminal, reserve ports 18080 and 9090. Use only synthetic data on a private network. The console generates synthetic accounts in `core_banking_test`. Run it separately from the integration suite.

```powershell
./scripts/performance.ps1
```

Set a password when prompted or supply `PERF_PASSWORD` before launch. Sign in at [127.0.0.1:9090](http://127.0.0.1:9090/) as `tester`. Export the result before starting another batch.

<details>
<summary>Build, deploy and open the console on ACK</summary>

Use the [cluster prerequisites](../deploy/README.md#prepare-the-environment). Create `banking-perf`, a separate `core_banking_test` schema and Redis DB 15. Set `$ns = 'banking-perf'` before using the Secret example. In this namespace provide `acr-pull` for the internal registry, [transaction-credentials](../deploy/README.md#supply-credentials) for the test dependencies and a `console-login` Secret with a `password` key.

Replace the four placeholders. Build both images with a fresh tag and use that same tag when rendering the deployment.

```powershell
$registry = '<push-host>/<namespace>'
$internal = '<pull-host>/<namespace>'
$mysql = '<private-mysql-host>'
$redis = '<private-redis-host>'
$version = 'perf-' + [guid]::NewGuid().ToString('N')
mvn -B package
if ($LASTEXITCODE) { throw 'Build failed' }
foreach ($item in @('transaction-service', 'performance-console')) {
    $file = if ($item -eq 'performance-console') { 'Dockerfile.performance' } else { 'Dockerfile' }
    $image = "$registry/${item}:$version"
    docker build -f $file -t $image .
    if ($LASTEXITCODE) { throw 'Image build failed' }
    docker push $image
    if ($LASTEXITCODE) { throw 'Image push failed' }
}
```

Inspect the rendered images and endpoints before applying. Restart both Deployments if only endpoint hostnames change.

```powershell
./deploy/performance/render.ps1 -MySqlHost $mysql -RedisHost $redis -Registry $internal -Tag $version
```

```powershell
./deploy/performance/render.ps1 -MySqlHost $mysql -RedisHost $redis -Registry $internal -Tag $version |
    kubectl -n banking-perf apply -f -
kubectl -n banking-perf rollout status deployment/transaction-service
kubectl -n banking-perf rollout status deployment/performance-console
```

```powershell
kubectl config current-context
kubectl -n banking-perf get deploy,pods -o wide
kubectl -n banking-perf port-forward --address 127.0.0.1 deployment/performance-console 9090:9090
```

Use the loopback URL above with the console Secret. Closing the port forward leaves the batch running.

</details>

## Performance and resilience

[Performance report](performance/performance-test-report.md) · [Resilience report](performance/resilience-test-report.md)

<details>
<summary>Repeat a benchmark or recovery exercise</summary>

Use a dedicated test cluster and fresh output paths. The calibration command creates `perf-echo` and the headless `perf-metrics` Service. Plans beginning with P0 use a fixed response. For posting trials select a non-P0 [plan](performance/evidence/baseline/runs.json), preserve its scenario and use fresh Pod names. Archive with Node.js.

```powershell
mvn -B -Dtest=PerformanceTest test
if ($LASTEXITCODE) { throw 'Generator tests failed' }
jar cf target/bench.jar -C target/test-classes com/abcbank/transaction/performance -C target/test-classes performance
kubectl -n banking-perf create configmap perf-bench-v1 --from-file=target/bench.jar
./deploy/performance/benchmark.ps1 -Name perf-echo -Cpu 1
kubectl -n banking-perf wait pod/perf-echo --for=condition=Ready --timeout=60s
$runs = Get-Content -Raw docs/performance/evidence/baseline/runs.json | ConvertFrom-Json
$item = $runs | Where-Object name -eq 'P0-100'
$plan = $item.run.plan
$plan.scenario = 'transfer'
$plan | Add-Member name $item.name
ConvertTo-Json -InputObject @($plan) | Set-Content target/repeat.json
./deploy/performance/benchmark.ps1 -Name perf-repeat -Plans target/repeat.json
./deploy/performance/collect.ps1 -Name perf-repeat
$env:PERF_RESULTS_DIR = 'target/repeat-results'
node deploy/performance/archive.mjs perf-repeat
```

Keep `perf-metrics`. Build the probe bundle in a fresh staging directory. For fixed-size trials hold two ready replicas on separate workers and restore HPA settings afterwards.

```powershell
mvn -B test-compile
if ($LASTEXITCODE) { throw 'Probe compilation failed' }
$classes = 'com/abcbank/transaction/performance'
New-Item -ItemType Directory -Path "target/probe-build/$classes"
Get-ChildItem "target/test-classes/$classes/*.class" -Exclude '*Test.class','*Test$*.class' |
    Copy-Item -Destination "target/probe-build/$classes"
jar cf target/probes.jar -C target/probe-build com
kubectl -n banking-perf create configmap perf-probes --from-file=bench.jar=target/probes.jar
```

Run `./deploy/performance/benchmark.ps1 -Name <probe> -Bundle perf-probes -Cpu 1` and collect `kubectl -n banking-perf logs -f <probe>`. Run one exercise at a time.

| Probe | Check |
| --- | --- |
| `perf-recovery-retry` | Lock retries, uncertain outcomes and replay |
| `perf-recovery-traffic` | Graceful replacement of the serving Pod under load |
| `perf-redis-recovery` | Redis proxy interruption, fallback and refill |
| `perf-recovery-race` | 100 successful debits, 900 declines |
| `perf-recovery-crash` | JVM exit while a request waits for a lock |
| `perf-recovery-node` | Worker reboot after 30 seconds of warm-up |

For the last two probes, add `-RunnerNode $runnerNode` using the survivor's hostname. Fault injection is a separate operator action. Verify the target and follow the [recorded procedures](performance/resilience-test-report.md) on an authorized test cluster. Confirm zero unresolved IDs, reconcile each account and restore both replicas before continuing.

Replay endurance and spike profiles sequentially.

```powershell
foreach ($case in 'endurance','spike') {
    $run = (Get-Content "docs/performance/evidence/$case/runs.json" -Raw | ConvertFrom-Json)[0]
    $plan = $run.run.plan
    $plan | Add-Member name $case
    ConvertTo-Json -InputObject @($plan) | Set-Content "target/$case.json"
    ./deploy/performance/benchmark.ps1 -Name "perf-$case" -Plans "target/$case.json" -Bundle perf-probes -Cpu 1
    ./deploy/performance/collect.ps1 -Name "perf-$case"
    $env:PERF_RESULTS_DIR = "target/repeat-$case"
    node deploy/performance/archive.mjs "perf-$case"
    if ($LASTEXITCODE -or (Import-Csv "$env:PERF_RESULTS_DIR/summary.csv").audit -ne 'true') { throw 'Check audit' }
}
```

Archive results before removing temporary test Pods, Services and ConfigMaps.

</details>
