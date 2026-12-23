# ADR-0001 · Replica placement and readiness

**Accepted · 22 December 2026** · [Architecture](../../ARCHITECTURE.md)

## Decision

Spread two stateless replicas across ACK workers. Include MySQL in readiness checks and let Redis failures fall back to MySQL.

## Rationale

A worker restart should leave a Pod able to post transfers and resolve earlier requests. Both replicas share the RDS writer. Removing both from service during a cache outage would interrupt payments unnecessarily.

## Evidence

During the worker reboot, one endpoint served alone for 53 seconds. Both were ready about 73 seconds after the restart request. All 60,000 measured transfers reconciled.

[Deployment](../../deploy/k8s/deployment.yaml) · [Recovery timeline](../performance/resilience-test-report.md)
