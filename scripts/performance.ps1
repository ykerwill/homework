# Run from PowerShell 7. The console and the application under test use separate JVMs.
param([switch]$SkipBuild, [switch]$Background)
$ErrorActionPreference = 'Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
$oldUser = $env:SPRING_DATASOURCE_USERNAME
$oldPassword = $env:SPRING_DATASOURCE_PASSWORD
$oldConsolePassword = $env:PERF_PASSWORD
$oldJavaHome = $env:JAVA_HOME
$oldPath = $env:Path
$detached = $false
$server = $null
$console = $null
function Test-Jdk21([string]$directory) {
    return $directory -and (Test-Path "$directory/bin/java.exe") -and
        (Test-Path "$directory/bin/javac.exe") -and (Test-Path "$directory/release") -and
        (Select-String -LiteralPath "$directory/release" -Pattern '^JAVA_VERSION="21(\.|")' -Quiet)
}

try {
    $consolePassword = $oldConsolePassword
    if ([string]::IsNullOrWhiteSpace($consolePassword)) {
        $consolePassword = Read-Host 'Set console password' -MaskInput
        if ([string]::IsNullOrWhiteSpace($consolePassword)) { throw 'Console password is required.' }
    }
    $env:PERF_PASSWORD = $null
    $jdk = $env:JAVA_HOME
    if ($env:JAVA21_HOME) {
        $jdk = $env:JAVA21_HOME
    } elseif ($jdk -and !(Test-Jdk21 $jdk) -and (Split-Path $jdk -Parent)) {
        # Windows installations often keep several JDKs in the same directory.
        $jdk = Get-ChildItem -LiteralPath (Split-Path $jdk -Parent) -Directory -ErrorAction SilentlyContinue |
            Where-Object { Test-Jdk21 $_.FullName } | Select-Object -First 1 -ExpandProperty FullName
    }
    if (!(Test-Jdk21 $jdk)) {
        throw 'JDK 21 required. Set JAVA21_HOME to the JDK 21 installation directory and retry.'
    }
    $env:JAVA_HOME = $jdk
    $env:Path = "$jdk\bin;$oldPath"
    Write-Host "Using JDK 21 ($jdk)"
    $java = "$env:JAVA_HOME/bin/java.exe"
    foreach ($port in 18080,9090) {
        if ([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $port) {
            throw "Local port $port is already in use."
        }
    }
    if (!$SkipBuild) {
        mvn.cmd -B -DskipTests package
        if ($LASTEXITCODE -ne 0) { throw 'Build failed.' }
    }
    if (!$oldUser) { $env:SPRING_DATASOURCE_USERNAME = Read-Host 'Local MySQL user' }
    if (!$oldPassword) { $env:SPRING_DATASOURCE_PASSWORD = Read-Host 'Local MySQL password' -MaskInput }

    $jar = 'target/transaction-service-0.1.0.jar'
    $serverArgs = @('-jar', $jar, '--server.address=127.0.0.1', '--server.port=18080',
        '--spring.datasource.url=jdbc:mysql://127.0.0.1:3306/core_banking_test',
        '--spring.data.redis.host=127.0.0.1', '--spring.data.redis.port=6379', '--spring.data.redis.database=15',
        '--logging.level.com.abcbank.transaction.web.support.AccessLogInterceptor=OFF')
    $server = Start-Process -FilePath $java -ArgumentList $serverArgs -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput target/performance-service.log -RedirectStandardError target/performance-service-error.log
    $until = [DateTime]::UtcNow.AddSeconds(90)
    do {
        if ($server.HasExited) {
            throw "Test service exited (code $($server.ExitCode)). Check target/performance-service-error.log and target/performance-service.log."
        }
        if ([DateTime]::UtcNow -gt $until) {
            throw 'Test service not ready after 90s. Check target/performance-service.log and target/performance-service-error.log.'
        }
        Start-Sleep -Milliseconds 500
        try { $health = Invoke-RestMethod http://127.0.0.1:18080/actuator/health/readiness -TimeoutSec 2 }
        catch { $health = $null }
    } until ($health.status -eq 'UP')

    $consoleArgs = @('-Dloader.path=target/test-classes',
        '-Dloader.main=com.abcbank.transaction.performance.PerformanceApplication',
        '-cp', $jar, 'org.springframework.boot.loader.launch.PropertiesLauncher')
    $env:PERF_PASSWORD = $consolePassword
    $console = Start-Process -FilePath $java -ArgumentList $consoleArgs -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput target/performance-console.log -RedirectStandardError target/performance-console-error.log
    $env:PERF_PASSWORD = $oldConsolePassword
    $until = [DateTime]::UtcNow.AddSeconds(30)
    do {
        if ($console.HasExited -or [DateTime]::UtcNow -gt $until) {
            throw 'Console failed. Check target/performance-console-error.log.'
        }
        Start-Sleep -Milliseconds 300
        try { $ready = Invoke-WebRequest http://127.0.0.1:9090/ -TimeoutSec 2 }
        catch { $ready = $null }
    } until ($ready.StatusCode -eq 200)
    Write-Host "http://127.0.0.1:9090/   Console PID $($console.Id)   Service PID $($server.Id)"
    $env:SPRING_DATASOURCE_PASSWORD = $oldPassword
    if ($Background) { $detached = $true; return }
    Write-Host 'Press Ctrl+C after the test to stop both processes.'
    while (!$server.HasExited -and !$console.HasExited) { Start-Sleep -Seconds 1 }
} finally {
    $env:PERF_PASSWORD = $oldConsolePassword
    $env:JAVA_HOME = $oldJavaHome
    $env:Path = $oldPath
    if (!$detached) {
        foreach ($process in $console,$server) {
            if ($process -and !$process.HasExited) { Stop-Process -InputObject $process }
        }
    }
    $env:SPRING_DATASOURCE_USERNAME = $oldUser
    $env:SPRING_DATASOURCE_PASSWORD = $oldPassword
    Pop-Location
}
