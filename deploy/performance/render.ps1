# Render the ACK overlay without credentials. Secrets are managed separately in banking-perf.
param(
    [Parameter(Mandatory)][ValidatePattern('^[a-zA-Z0-9.-]+$')][string]$MySqlHost,
    [Parameter(Mandatory)][ValidatePattern('^[a-zA-Z0-9.-]+$')][string]$RedisHost,
    [Parameter(Mandatory)][ValidatePattern('^[a-z0-9.-]+/[a-z0-9_-]+$')][string]$Registry,
    [Parameter(Mandatory)][ValidatePattern('^[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127}$')][string]$Tag
)
$ErrorActionPreference = 'Stop'
$yaml = (kubectl kustomize $PSScriptRoot) -join "`n"
if ($LASTEXITCODE) { throw 'Kustomize failed' }
$yaml = $yaml.Replace('jdbc:mysql://mysql:', "jdbc:mysql://${MySqlHost}:").
    Replace('PERF_DB_HOST: mysql', "PERF_DB_HOST: $MySqlHost").
    Replace('SPRING_DATA_REDIS_HOST: redis', "SPRING_DATA_REDIS_HOST: $RedisHost")
foreach ($name in 'transaction-service', 'performance-console') {
    $image = "$Registry/${name}:$Tag"
    $yaml = $yaml.Replace("image: localhost/${name}:0.1.0", "image: $image")
    if (!$yaml.Contains("image: $image")) { throw "Missing image for $name" }
}
if (!$yaml.Contains("jdbc:mysql://${MySqlHost}:3306/core_banking_test") -or
        !$yaml.Contains("PERF_DB_HOST: $MySqlHost") -or !$yaml.Contains("SPRING_DATA_REDIS_HOST: $RedisHost") -or
        !$yaml.Contains('SPRING_DATA_REDIS_DATABASE: "15"') -or $yaml.Contains('image: localhost/')) {
    throw 'Unexpected performance environment configuration'
}
$yaml
