# OpenBounty Performance & Concurrency Benchmarks

Reproducible **k6** load and concurrency stress tests targeting cached marketplace reads and PostgreSQL `SELECT ... FOR UPDATE` pessimistic lock contention.

## Prerequisites

1. Start PostgreSQL 16, Redis 7.2, and the OpenBounty API:
   ```bash
   docker compose up -d --build
   ```
2. Install [Grafana k6](https://k6.io/docs/get-started/installation/).

## Benchmarks

### 1. Cached Catalog & Analytics Throughput (`bounty-catalog-load.js`)
Simulates 1,000 req/sec across `GET /api/bounties` and `GET /api/analytics/overview` verifying Redis cache-aside latency (`p99 < 50ms`) and `X-Correlation-ID` propagation.
```bash
# Optional: disable or raise general rate limit when benchmarking raw throughput
k6 run perf/k6/bounty-catalog-load.js
```

### 2. Concurrent Proposal Acceptance Contention (`proposal-contention-stress.js`)
Spawns 10 competing developers submitting proposals and fires simultaneous `PATCH /api/proposals/{id}/accept` requests against a single bounty to validate zero 5xx errors and strict single-winner serialization.
```bash
k6 run perf/k6/proposal-contention-stress.js
```

## Telemetry Inspection

While benchmarks execute, scrape live Micrometer Prometheus counters and timers:
```bash
curl http://localhost:8080/actuator/prometheus | grep -E "bounties_funded|milestones_approved|ledger_transactions|disputes_"
```
