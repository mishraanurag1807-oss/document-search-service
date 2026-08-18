# Production Readiness Analysis

Honest assessment of what this prototype has, and what it would take to run it at the scale described in the assignment (10M+ documents, 1000+ concurrent searches/sec, <500ms p95, 99.95% availability).

## Scalability — handling 100x growth

**Today**: single-node Postgres, single-node Elasticsearch, single-node Qdrant, 6 Kafka partitions, stateless search-api/indexer-worker (both horizontally scalable already — no in-process state, rate limits and cache live in Redis).

**At 100x (1B+ documents, 100K+ concurrent searches/sec)**:
- **Elasticsearch**: move from 1 shard to a sharded, multi-node cluster sized for the target query rate (rule of thumb: shard for both storage — keep shards under ~50GB — and query parallelism). Add dedicated coordinating nodes to absorb fan-out/fan-in cost. Introduce index lifecycle management (hot/warm/cold tiers) if older documents are queried less.
- **Postgres**: read replicas for `GET /documents/{id}` traffic; the write path (`POST`) is low-volume relative to search traffic so vertical scaling + connection pooling (already using HikariCP) goes a long way before sharding Postgres itself is needed. If write volume also grows 100x, partition `documents` by tenant_id range or move large tenants to dedicated instances.
- **Kafka**: increase `document-events` partitions (bounds indexer-worker parallelism) and indexer-worker replicas together; partition count should be set for target throughput, not changed casually later (repartitioning changes tenant-to-partition mapping and thus ordering guarantees).
- **Qdrant**: enable Qdrant's native sharding/replication (it supports distributed mode) once single-node capacity is exceeded.
- **search-api**: already stateless — scale via replica count behind a load balancer; the actual bottleneck at 100x is almost always the datastores, not this tier.

## Resilience

**Implemented in the prototype**:
- Resilience4j circuit breakers + retries around Elasticsearch, Qdrant, and Kafka-publish calls (`search-api/src/main/resources/application.yml`), so a struggling dependency degrades (open circuit → fast-fail with 503) instead of cascading into thread-pool exhaustion.
- Kafka consumer retry (3× fixed backoff) + dead-letter topic (`document-events.DLT`) so a single poison message marks one document `FAILED` instead of blocking its partition indefinitely.
- Health checks for all 5 dependencies, independently reported (`GET /health`).

**Not implemented, needed for production**:
- **Outbox pattern** for the Postgres→Kafka publish: currently if the Kafka publish fails after the Postgres commit, the document is stuck `PENDING` until manually replayed. A transactional outbox table + relay poller (or Debezium CDC off the `documents` table) closes this gap.
- **Elasticsearch/Qdrant replica failover**: single-node today; production needs multi-node with automatic leader election (Elasticsearch has this natively; Qdrant's distributed mode needs explicit configuration).
- **Bulkheading**: separate thread pools / connection pools per downstream dependency so one exhausted pool (e.g., Elasticsearch under load) can't starve requests that only need Postgres.

## Security

**Implemented**:
- Tenant isolation enforced independently at every layer (ingress filter, Postgres query scoping, Elasticsearch/Qdrant mandatory filters) — see `docs/ARCHITECTURE.md` §7.
- Input validation on the write path (Bean Validation on `CreateDocumentRequest`).
- Per-tenant rate limiting to prevent one tenant from degrading service for others.

**Not implemented, needed for production**:
- **AuthN/AuthZ**: `X-Tenant-Id` is trusted as-is with no cryptographic verification — anyone who knows a tenant id can act as that tenant. Production needs real authentication (OAuth2/JWT with a `tenant_id` claim verified server-side, not client-supplied) and authorization (scopes/roles per API operation).
- **Encryption in transit**: docker-compose runs everything over plaintext HTTP internally and disables Elasticsearch's security plugin (`xpack.security.enabled: false`) for local dev simplicity. Production needs TLS everywhere (client↔search-api, search-api↔ES/Qdrant/Postgres/Redis/Kafka) and Elasticsearch security re-enabled with role-based access.
- **Encryption at rest**: Postgres/Elasticsearch/Qdrant volumes are unencrypted local volumes here; production needs disk-level encryption (standard on managed cloud offerings — RDS, Elastic Cloud, Qdrant Cloud — or LUKS/dm-crypt self-managed).
- **API security**: no WAF, no request signing, no secrets management (DB/Redis credentials are plaintext env vars in `docker-compose.yml` — production needs a secrets manager, e.g. Vault/AWS Secrets Manager, injected at deploy time).
- **Postgres row-level security** as a second, database-enforced tenant isolation layer independent of application code (see ARCHITECTURE.md §7).

## Observability

**Implemented**: structured logs (Spring Boot default), `/health` with per-dependency status, Actuator `/actuator/metrics` and `/actuator/prometheus` exposed (Micrometer + Resilience4j metrics auto-registered).

**Not implemented, needed for production**:
- **Distributed tracing** (OpenTelemetry, propagating a trace id from `search-api` through Kafka into `indexer-worker` and out to ES/Qdrant calls) — currently there's no way to follow one document's journey through the async pipeline except grepping logs by document id.
- **Centralized log aggregation** (ELK/Loki) — logs currently only go to stdout, fine for `docker compose logs` but not for a multi-instance deployment.
- **Dashboards + alerting** on the metrics already being emitted: p95/p99 search latency, circuit breaker state transitions, Kafka consumer lag (a strong proxy for indexing freshness), rate-limit rejection rate per tenant.
- **SLO-based alerting** tied to the 500ms p95 / 99.95% availability targets, not just infrastructure-level alerts.

## Performance

**Implemented**: BM25 relevance via Elasticsearch, Redis cache-aside on search results (30s TTL), connection pooling (HikariCP), async indexing so write latency isn't coupled to search-index latency.

**Implemented (partial)**: a load test exists (`docs/benchmark.sh`, results in `docs/PERFORMANCE.md`) covering keyword/semantic/hybrid/faceted search under concurrency, with real p50/p95/p99 numbers. It runs on a single laptop with the client colocated with the whole stack, at a 300-document scale — useful as a design sanity-check (e.g. proving the cache actually reduces latency), not as evidence toward the 500ms p95 / 1000 req/s production target.

**Not implemented, needed for production**:
- **Load testing at production scale** — a real readiness assessment needs a tool like k6 or Gatling, a benchmark client on separate hardware from the system under test, and a realistically-sized (10M+ document) dataset against a properly provisioned cluster, not a single-laptop 300-document run.
- **Index tuning**: Elasticsearch refresh interval, shard count, and analyzer configuration are all defaults here; production tuning requires knowing actual document size/count and query patterns.
- **Query-time cost controls**: no query complexity limits (e.g., a pathological `q=` value with many wildcard terms could be expensive) — needs guardrails before exposing search to untrusted input at scale.

## Operations

**Implemented**: `docker-compose.yml` for local/dev multi-service orchestration, Flyway-managed schema migrations (versioned, repeatable), stateless app tier ready for horizontal scaling.

**Not implemented, needed for production**:
- **Real deployment target** (Kubernetes/ECS/etc.) — docker-compose is a dev tool, not a production orchestrator; no rolling-update strategy, no pod autoscaling, no resource limits configured here.
- **Zero-downtime deploys**: `docs/blue_green/` demonstrates the cutover mechanism (nginx in front of two app instances, health-gated switch, instant rollback — see that folder's README for the walkthrough) using docker-compose, which proves the mechanism but is not itself a production orchestrator. A real deployment still needs readiness/liveness probes wired to `/health` (or split into separate liveness vs. readiness checks — today `/health` conflates "is the process up" with "are all dependencies reachable," which is fine for `docker-compose` but wrong for k8s liveness probes, which should never depend on downstream services) and a real load balancer / orchestrator-native rolling or blue-green strategy (k8s Deployment/Argo Rollouts, an ALB with weighted target groups, etc.) in place of the nginx stand-in.
- **Backup/recovery**: Postgres has no backup schedule configured; Elasticsearch/Qdrant have no snapshot policy. Production needs automated backups with tested restore procedures and a documented RPO/RTO.
- **Capacity planning & runbooks**: none exist yet; needed before an on-call rotation could operate this safely.

## SLA — achieving 99.95% availability

99.95% allows roughly 4.4 hours of downtime per year (~22 minutes/month). To credibly hit that:

1. **No single point of failure** in the critical read path — today, single-node Postgres/Elasticsearch/Qdrant are each one. Multi-AZ replicas with automatic failover for all three are the prerequisite.
2. **Degrade, don't fail, on partial outages** — this is where the resilience work already done pays off: if Qdrant is down, `mode=keyword` search should keep working (it does, since the two search paths are independent); if Elasticsearch is down, `GET /documents/{id}` should keep working (it does, since it only reads Postgres). The one path that doesn't degrade gracefully today is `mode=semantic` search when Qdrant is down — it would need a fallback to keyword search rather than an error.
3. **Deploys must not cause downtime** — rolling/blue-green deploys (Bonus item, not implemented) are required; a maintenance-window deploy model can't hit 99.95%.
4. **Fast detection** — the observability gaps above (tracing, alerting) directly limit how quickly a real incident would be caught and mitigated, which is the other half of the availability equation alongside redundancy.
