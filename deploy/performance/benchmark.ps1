param(
    [Parameter(Mandatory)][ValidatePattern('^perf-[a-z0-9-]+$')][string]$Name,
    [string]$Plans,
    [string]$Bundle = 'perf-bench-v1',
    [string]$Cpu = '500m',
    [string]$RunnerNode
)
$ErrorActionPreference = 'Stop'
$ns = 'banking-perf'
function New-TestResource($resource) {
    $resource | ConvertTo-Json -Depth 40 -Compress | kubectl -n $ns create --validate=false -f -
    if ($LASTEXITCODE) { throw 'Test resource creation failed' }
}
$spec = (kubectl -n $ns get deployment performance-console -o json | ConvertFrom-Json).spec.template.spec
$spec | Add-Member restartPolicy Never -Force
$spec | Add-Member activeDeadlineSeconds 5400 -Force
$spec.volumes += @{name='benchmark';configMap=@{name=$Bundle}}
$c = $spec.containers[0]
$c.name = 'runner'
$c.resources.limits.cpu = $Cpu
$c.volumeMounts += @{name='benchmark';mountPath='/bench';readOnly=$true}
$c.env = @($c.env | Where-Object name -eq PERF_DB_HOST)
$main = 'Benchmark'
if ($Name -eq 'perf-echo') {
    $main = 'CalibrationServer'
    $c.PSObject.Properties.Remove('envFrom')
    $c.PSObject.Properties.Remove('env')
    foreach ($service in 'perf-echo','perf-metrics') {
        $settings = @{selector=@{app=$service};ports=@(@{port=8080;targetPort=8080})}
        if ($service -eq 'perf-metrics') {
            $settings.clusterIP = 'None'
            $settings.selector.app = 'transaction-service'
        }
        New-TestResource @{apiVersion='v1';kind='Service';metadata=@{name=$service};spec=$settings}
    }
}
if ($Name -in 'perf-recovery-crash','perf-recovery-node') {
    $main = 'RecoveryProbe'
    $pods = (kubectl -n $ns get pods -l app=transaction-service -o json | ConvertFrom-Json).items
    $local = @($pods | Where-Object { $_.spec.nodeName -eq $RunnerNode })
    $remote = @($pods | Where-Object { $_.spec.nodeName -ne $RunnerNode })
    if (!$RunnerNode -or $local.Count -ne 1 -or $remote.Count -ne 1 -or
        !$local[0].status.containerStatuses[0].ready -or !$remote[0].status.containerStatuses[0].ready) {
        throw 'Two ready replicas on separate nodes required'
    }
    $spec | Add-Member nodeSelector @{'kubernetes.io/hostname'=$RunnerNode} -Force
    $c.env += @(@{name='TARGET_IP';value=$remote[0].status.podIP},@{name='SURVIVOR_IP';value=$local[0].status.podIP})
    Write-Output "Target $($remote[0].metadata.name), survivor $($local[0].metadata.name)"
} elseif ($Name -in 'perf-recovery-retry','perf-recovery-traffic','perf-recovery-race') {
    $main = 'RecoveryProbe'
} elseif ($Name -eq 'perf-redis-recovery') {
    $main = 'RedisRecoveryProbe'
    $app = (kubectl -n $ns get deployment transaction-service -o json | ConvertFrom-Json).spec.template.spec.containers[0]
    if (!$app.envFrom[0].configMapRef.name) { throw 'Missing test configuration' }
    $c.envFrom = $app.envFrom
    $c.image = $app.image
}
$command = @('java','-XX:MaxRAMPercentage=60','-Dloader.path=/bench/bench.jar',
    "-Dloader.main=com.abcbank.transaction.performance.$main",'-cp','/app/app.jar',
    'org.springframework.boot.loader.launch.PropertiesLauncher')
if ($main -eq 'RecoveryProbe') {
    $command += $Name.Substring('perf-recovery-'.Length)
} elseif ($Plans) {
    foreach ($plan in (Get-Content -Raw $Plans | ConvertFrom-Json)) {
        $command += ($plan | ConvertTo-Json -Compress)
    }
}
$c | Add-Member command $command -Force
New-TestResource @{apiVersion='v1';kind='Pod';metadata=@{name=$Name;labels=@{app=$Name;'transaction-client'='true'}};spec=$spec}
