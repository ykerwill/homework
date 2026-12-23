param([Parameter(Mandatory)][ValidatePattern('^perf-[a-z0-9-]+$')][string]$Name)
$ErrorActionPreference = 'Stop'
$ns = 'banking-perf'
$end = (Get-Date).AddMinutes(95)
$previous = ''
do {
    $phase = kubectl -n $ns --request-timeout=20s get pod $Name -o jsonpath='{.status.phase}'
    if ($LASTEXITCODE) { Start-Sleep 10; continue }
    $at = [DateTime]::UtcNow.ToString('o')
    if ($Name -like 'perf-hpa*') {
        $status = kubectl -n $ns --request-timeout=15s get hpa transaction-service -o json
        if (!$LASTEXITCODE) {
            $hpa = ($status | ConvertFrom-Json).status
            $cpu = $hpa.currentMetrics[0].resource.current.averageUtilization
            "$at,$($hpa.currentReplicas),$($hpa.desiredReplicas),$cpu" | Add-Content "target/$Name-hpa.csv"
        }
    }
    $usage = kubectl -n $ns --request-timeout=20s top pods --no-headers
    if (!$LASTEXITCODE) {
        foreach ($row in $usage) {
            $pod,$cpu,$memory = $row -split '\s+'
            "$at,$pod,$cpu,$memory" | Add-Content "target/$Name-usage.csv"
        }
    }
    $last = kubectl -n $ns --request-timeout=20s logs $Name --tail=5
    $last | Where-Object {$_ -match '^(START|DONE) '} | Select-Object -Last 1 | ForEach-Object {
        if ($_ -ne $previous) {Write-Output $_; $previous = $_}
    }
    if ($phase -in 'Succeeded','Failed') {
        $raw = kubectl -n $ns --request-timeout=120s logs $Name
        if (!$LASTEXITCODE -and $raw) {
            $raw | Set-Content "target/$Name.log"
            $raw | Where-Object {$_ -match '^DONE '}
            if ($phase -eq 'Failed') {throw "Review $Name"}
            return
        }
    }
    Start-Sleep 18
} while ((Get-Date) -lt $end)
throw 'Collection timed out'
