# ADR-0005 · Database connection budget

**Accepted · 23 December 2026** · [Architecture](../../ARCHITECTURE.md)

## Decision

Enable Java 21 virtual threads and cap HikariCP at 15 connections per replica. Four steady-state replicas can hold up to 60 connections.

## Rationale

Virtual threads reduce the cost of waiting. Each database operation still needs a connection. Raising the pool from 15 to 20 adds a third more connections for 5.4% higher throughput at 128 clients and no gain at 32.

## Evidence

| Pool per Pod | 32 clients, TPS | 128 clients, TPS | Worst run P95 at 128 |
| ---: | ---: | ---: | ---: |
| 10 | 3,182 | 3,110 | 90.4 ms |
| **15** | **3,416** | **3,468** | **93.4 ms** |
| 20 | 3,384 | 3,655 | 97.9 ms |

[Pool trials](../performance/evidence/connection-pool/summary.csv) · [Virtual thread comparison](../performance/evidence/virtual-threads/summary.csv)
