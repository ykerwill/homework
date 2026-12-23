# Kubernetes deployment

Run from the repository root with PowerShell 7, Docker and kubectl. Use two schedulable workers, CPU metrics and a private namespace for synthetic data. For load testing use the [performance overlay](../docs/testing.md#performance-console) in its own namespace.

## Prepare the environment

Use the [local schema definition](../README.md#run-locally) on the MySQL writer. Allow Pods to reach MySQL and Redis privately. Grant registry pull access through the cluster identity or service account.

```powershell
kubectl config current-context
kubectl get nodes
kubectl top nodes
$ns = 'banking-demo'
kubectl create namespace $ns  # first deployment only
```

## Build and configure

<details>
<summary>Publish the image and set private endpoints</summary>

Authenticate to the registry. Use a unique tag for each release.

```powershell
mvn -B package
if ($LASTEXITCODE) { throw 'Build failed' }
$registry = Read-Host 'Registry host and namespace, without scheme'
$tag = Read-Host 'New image tag'
$image = "$registry/transaction-service:$tag"
docker build -t $image .
if ($LASTEXITCODE) { throw 'Image build failed' }
docker push $image
if ($LASTEXITCODE) { throw 'Push failed' }
```

Render a private copy with your cluster's pull address and hosts.

```powershell
$dir = Join-Path 'target' ("release-" + [guid]::NewGuid().ToString('N'))
Copy-Item deploy/k8s $dir -Recurse
$mysql = Read-Host 'Private MySQL host'
$redis = Read-Host 'Private Redis host'
$pullImage = Read-Host 'Cluster image reference including tag (Enter to use build reference)'
if (!$pullImage) { $pullImage = $image }
(Get-Content "$dir/deployment.yaml" -Raw).Replace('localhost/transaction-service:0.1.0', $pullImage) |
    Set-Content "$dir/deployment.yaml"
(Get-Content "$dir/application.env" -Raw).Replace('jdbc:mysql://mysql:', "jdbc:mysql://${mysql}:").Replace('REDIS_HOST=redis', "REDIS_HOST=$redis") |
    Set-Content "$dir/application.env"
kubectl kustomize $dir
```

</details>

## Supply credentials

<details>
<summary>Create transaction-credentials once, or use your secret manager</summary>

```powershell
$credentials = @{
    SPRING_DATASOURCE_USERNAME = Read-Host 'MySQL user'
    SPRING_DATASOURCE_PASSWORD = Read-Host 'MySQL password' -MaskInput
    SPRING_DATA_REDIS_PASSWORD = Read-Host 'Redis password' -MaskInput
}
try {
    @{ apiVersion='v1'; kind='Secret'; metadata=@{name='transaction-credentials'}
       type='Opaque'; stringData=$credentials } | ConvertTo-Json -Depth 4 |
       kubectl -n $ns create -f -
} finally {
    Remove-Variable credentials
}
```

Restart the Deployment after rotating credentials.

</details>

## Roll out and verify

```powershell
if (!$dir -or !(Test-Path "$dir/kustomization.yaml")) { throw 'Prepare the release directory first' }
kubectl -n $ns apply --dry-run=server -k $dir
if ($LASTEXITCODE) { throw 'Server validation failed' }
kubectl -n $ns apply -k $dir
if ($LASTEXITCODE) { throw 'Deployment failed' }
kubectl -n $ns rollout status deployment/transaction-service --timeout=5m
kubectl -n $ns get pods -l app=transaction-service -o wide
kubectl -n $ns get svc,hpa,pdb,networkpolicy
kubectl -n $ns get endpointslice -l kubernetes.io/service-name=transaction-service -o yaml
kubectl -n $ns top pods
```

Expect two ready endpoints on separate workers at idle. Check CPU metrics if the HPA reports unknown utilization. For rollback, confirm schema compatibility, then run `kubectl -n $ns rollout undo deployment/transaction-service`. Database migrations remain in place.

## Access and monitoring

<details>
<summary>Verify network policy and configure Prometheus</summary>

The API has no authentication. Keep it private. Verify the [ingress policy](k8s/networkpolicy.yaml) with both clients before sharing the environment.

```powershell
$url = 'http://transaction-service:8080/actuator/health/readiness'
kubectl -n $ns run allowed --image=busybox:1.37 --labels=transaction-client=true --restart=Never --rm -i -- wget -T 5 -qO- $url
kubectl -n $ns run denied --image=busybox:1.37 --restart=Never --rm -i -- wget -T 5 -qO- $url
```

Expect `UP` only for the labeled client. Confirm the other client resolves DNS but cannot connect. If both succeed, check network policy enforcement.

For managed Prometheus, allow collector access first and confirm custom metric charges. The [PodMonitor](ack/pod-monitor.yaml) samples every 30 seconds.

```powershell
kubectl -n $ns apply -f deploy/ack/pod-monitor.yaml
kubectl -n $ns get podmonitor transaction-service
```

```promql
count(bank_transfer_retries_total{namespace="banking-demo"})
sum by (result) (rate(bank_transfer_responses_total{namespace="banking-demo"}[2m]))
sum(rate(bank_transfer_retries_total{namespace="banking-demo"}[2m]))
max by (pod) (hikaricp_connections_pending{namespace="banking-demo"})
```

</details>
