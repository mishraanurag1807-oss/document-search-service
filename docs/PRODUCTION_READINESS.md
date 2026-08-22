# Production Readiness Analysis

Honest assessment of what this prototype has, and what it would take to run it at the scale described in the assignment (10M+ documents, 1000+ concurrent searches/sec, <500ms p95, 99.95% availability).

## Scalability — handling 100x growth

**Today**: a real 3-node Elasticsearch cluster (3 shards × 1 replica, verified `status: green` with shards actually distributed across all 3 nodes — not a single-node stand-in), one Postgres primary + one streaming replica, 12 Kafka partitions, stateless search-api/indexer-worker (both horizontally scalable already — no in-process state, rate limits and cache live in Redis). `documents` is already hash-partitioned by `tenant_id` (8 partitions) and indexer-worker already reads from the replica rather than the primary — see `docs/ARCHITECTURE.md` §7. **`docs/SCALE_TEST.md` has real measured evidence at 2,000,000 documents / 20 tenants** — not just this section's projections — including a live node-failure/recovery test (killed one ES node mid-load, search kept working off the surviving replicas, cluster self-healed to green in ~15s on restart).

**At 100x (1B+ documents, 100K+ concurrent searches/sec)**:
- **Elasticsearch**: the current 3 shards would need to grow with data volume (rule of thumb: shard for both storage — keep shards under ~50GB — and query parallelism; `docs/SCALE_TEST.md` measured ≈1.5KB/doc, so 3 shards stays comfortably under that ceiling even at 10M docs — the real constraint at 1B+ is query parallelism and node count, not shard storage size). Add dedicated coordinating nodes to absorb fan-out/fan-in cost. Introduce index lifecycle management (hot/warm/cold tiers) if older documents are queried less. Vector search (dense_vector/kNN) scales with the same cluster — no second system to size separately, which is the point of not running a dedicated vector database here (see ARCHITECTURE.md §9).
- **Postgres**: the partition modulus (8) isn't cheap to change later — repartitioning needs a split/migration, not a config flag, so production sizing needs real tenant-count/volume numbers before committing to a modulus, not the demo value used here. If write volume grows 100x, add more replicas and/or route reads across them (today there's exactly one, used only by indexer-worker); if a handful of tenants dominate volume, consider dedicated partitions/instances for them specifically rather than growing the modulus uniformly.
- **Kafka**: increase `document-events` partitions (bounds indexer-worker parallelism, and Spring's per-partition consumer concurrency — see ARCHITECTURE.md §11) and indexer-worker replicas together; partition count should be set for target throughput, not changed casually later (repartitioning changes tenant-to-partition mapping and thus ordering guarantees). At the assignment's 1M+ events/sec target: roughly 200 partitions across a 3+ broker cluster at a conservative ~5k msgs/sec/partition, replication-factor 3, `min.insync.replicas` 2 — see ARCHITECTURE.md §11 for the full arithmetic.
- **search-api**: already stateless — scale via replica count behind a load balancer; the actual bottleneck at 100x is almost always the datastores, not this tier.

## Resilience

**Implemented in the prototype**:
- Resilience4j circuit breakers + retries around Elasticsearch and the outbox's Kafka-publish calls (`search-api/src/main/resources/application.yml`), so a struggling dependency degrades (open circuit → fast-fail) instead of cascading into thread-pool exhaustion.
- **Transactional outbox** (`document_outbox` table + `OutboxRelay`): closes the classic dual-write gap. The document mutation and the outbox row are written in one Postgres transaction, so "the write happened" and "an event will be published" are atomic — a Kafka publish failure no longer strands a document `PENDING` forever, it just gets retried on the next poll. At-least-once delivery, made safe by indexer-worker's writes being idempotent upserts. Considered Debezium CDC (reading the Postgres WAL directly) as the alternative — it closes the same gap even against writers that bypass the app entirely, at the cost of standing up Debezium + Kafka Connect; the outbox was more tractable to actually build here and is the more common answer at this scale.
- Kafka consumer retry (3× fixed backoff) + dead-letter topic (`document-events.DLT`) so a single poison message marks one document `FAILED` instead of blocking its partition indefinitely.
- **Postgres streaming replication** (primary + one async replica, real `pg_basebackup`) — not just documented, actually running; see ARCHITECTURE.md §7.
- Health checks for all dependencies, independently reported (`GET /health`).

**Implemented, and actually tested, not just configured**:
- **Elasticsearch replica failover**: a real 3-node cluster with automatic leader election (native to Elasticsearch) — and this was live-tested, not assumed: killing one node mid-operation left search working immediately off the surviving nodes' replica shards, with cluster health correctly reporting `yellow` (reduced redundancy, not silently hidden) and self-healing back to `green` within ~15 seconds of the node rejoining. See `docs/SCALE_TEST.md`.
- **Bulkheading**: `@Bulkhead(name = "elasticsearch")` (Resilience4j, semaphore-based, 50 concurrent calls) around every Elasticsearch call in `ElasticsearchSearchService` — caps how many request threads can be blocked waiting on ES at once, so a saturated search layer can't eventually starve the shared servlet thread pool and take down requests that don't even touch ES (e.g. `GET /documents/{id}`, which only reads Postgres). Overload now surfaces as a real `503` to the caller (`GlobalExceptionHandler`) instead of being silently swallowed — see `SearchOrchestrator`'s comment on why the single-mode search paths rethrow overload signals while hybrid's per-leg fallback deliberately still degrades to partial results.

**Not implemented, needed for production**:
- **Postgres synchronous replication / automatic failover**: the replica here is async (default `pg_basebackup -R` behavior) — a primary crash can lose the last few transactions that hadn't streamed yet, and promoting the replica to primary is a manual `pg_ctl promote` today, not automatic. Production needs either synchronous replication (accepting the latency cost) or a failover manager (Patroni, or a managed offering's built-in failover) for an RPO/RTO that fits the SLA. (Unlike the Elasticsearch failover above, this one has not been live-tested — killing the Postgres primary to verify what actually happens was not done in this pass.)

## Security

**Implemented**:
- Tenant isolation enforced independently at every layer (ingress filter, Postgres query scoping, Elasticsearch mandatory filters, partition-level physical segmentation) — see `docs/ARCHITECTURE.md` §12.
- **Per-document ACLs**: `permissions` (`{principalId, role}`) let a document be shared with specific principals within a tenant, independent of tenant-level isolation — a second, finer-grained access dimension, not a replacement for it. See ARCHITECTURE.md §8 for the nested-vs-flattened query trade-off.
- Input validation on the write path (Bean Validation on `CreateDocumentRequest`).
- Per-tenant rate limiting to prevent one tenant from degrading service for others.

**Not implemented, needed for production**:
- **AuthN/AuthZ**: `X-Tenant-Id` is trusted as-is with no cryptographic verification — anyone who knows a tenant id can act as that tenant. Production needs real authentication (OAuth2/JWT with a `tenant_id` claim verified server-side, not client-supplied) and authorization (scopes/roles per API operation). The `permissions`/ACL feature above is a *data model* for fine-grained access, not an authz enforcement point — nothing today verifies the caller actually *is* the principal it's filtering by; that's a real gap between "we can query by ACL" and "the ACL is actually enforced."
- **`/admin/reindex` has no authz at all** — anyone who can reach search-api can trigger a reindex for any tenant (see ARCHITECTURE.md §4).
- **Encryption in transit**: docker-compose runs everything over plaintext HTTP/Postgres-wire-protocol internally and disables Elasticsearch's security plugin (`xpack.security.enabled: false`) for local dev simplicity — the primary→replica replication stream is also unencrypted. Production needs TLS everywhere and Elasticsearch security re-enabled with role-based access.
- **Encryption at rest**: Postgres/Elasticsearch volumes are unencrypted local volumes here; production needs disk-level encryption (standard on managed cloud offerings — RDS, Elastic Cloud — or LUKS/dm-crypt self-managed).
- **API security**: no WAF, no request signing, no secrets management (DB/Redis credentials are plaintext env vars in `docker-compose.yml`, and Postgres replication uses `POSTGRES_HOST_AUTH_METHOD=trust` — both explicitly dev-only, see the compose file's comments — production needs a secrets manager, e.g. Vault/AWS Secrets Manager, injected at deploy time, and real password/certificate-based replication auth).
- **Postgres row-level security** as a second, database-enforced tenant isolation layer independent of application code (see ARCHITECTURE.md §12).

## Observability

**Implemented**: structured logs (Spring Boot default), `/health` with per-dependency status, Actuator `/actuator/metrics` and `/actuator/prometheus` exposed (Micrometer + Resilience4j metrics auto-registered).

**Not implemented, needed for production**:
- **Distributed tracing** (OpenTelemetry, propagating a trace id from `search-api` through the outbox and Kafka into `indexer-worker` and out to its Elasticsearch/replica calls) — currently there's no way to follow one document's journey through the async pipeline except grepping logs by document id.
- **Outbox lag monitoring**: no metric today on how far `OutboxRelay` is falling behind (age of the oldest unpublished row) — a real gap, since that's the leading indicator of Kafka publish trouble before it becomes a customer-visible indexing delay.
- **Centralized log aggregation** (ELK/Loki) — logs currently only go to stdout, fine for `docker compose logs` but not for a multi-instance deployment.
- **Dashboards + alerting** on the metrics already being emitted: p95/p99 search latency, circuit breaker state transitions, Kafka consumer lag (a strong proxy for indexing freshness), rate-limit rejection rate per tenant.
- **SLO-based alerting** tied to the 500ms p95 / 99.95% availability targets, not just infrastructure-level alerts.

## Performance

**Implemented**: BM25 relevance via Elasticsearch, Redis cache-aside on search results (30s TTL), connection pooling (HikariCP), async indexing so write latency isn't coupled to search-index latency, a `MAX_QUERY_LENGTH` guardrail (500 chars) plus `mode` validation on `GET /search` rejecting malformed requests with a 400 before they reach Elasticsearch at all.

**Implemented, at two different scales**:
- `docs/benchmark.sh` / `docs/PERFORMANCE.md`: keyword/semantic/hybrid/faceted search under concurrency at a 300-document scale — a design sanity-check (e.g. proving the cache actually reduces latency), not scale evidence.
- `docs/scale_bulk_load.py` + `docs/scale_search_benchmark.sh` / `docs/SCALE_TEST.md`: the same search modes, through the real API (cache, bulkhead, tenant filter), against **2,000,000 documents across 20 tenants** on the real 3-node Elasticsearch cluster. Every p50/p95/p99 stayed under 500ms even at this scale — a materially stronger data point than the 300-document run, though still 20% of the assignment's 10M+ target, and real sizing math (measured ≈1.5KB/doc, not a guess) extrapolating the rest of the way. Two isolated `max`-latency outliers (~350-490ms, out of 300 requests each) were found and reported honestly rather than dropped from the writeup — see `docs/SCALE_TEST.md` for the likely cause (shared-hardware resource contention, not an architectural issue) and what would be needed to confirm that.

**Not implemented, needed for production**:
- **Load testing at the literal production scale** — 2M documents / 20 concurrent requests is real evidence, not the 10M+ documents / 1000+ concurrent target. A real readiness assessment still needs a tool like k6 or Gatling, a benchmark client on separate hardware from the system under test, and both axes (volume *and* concurrency) pushed simultaneously, which `docs/SCALE_TEST.md` explicitly does not claim to have done.
- **Index tuning**: Elasticsearch refresh interval and analyzer configuration are still defaults (shard count is no longer a default — see Scalability above); production tuning requires knowing actual document size/count and query patterns.

## Operations

**Implemented**: `docker-compose.yml` for local/dev multi-service orchestration, Flyway-managed schema migrations (versioned, repeatable), stateless app tier ready for horizontal scaling.

**Not implemented, needed for production**:
- **Real deployment target** (Kubernetes/ECS/etc.) — docker-compose is a dev tool, not a production orchestrator; no rolling-update strategy, no pod autoscaling, no resource limits configured here.
- **Zero-downtime deploys**: `docs/blue_green/` demonstrates the cutover mechanism (nginx in front of two app instances, health-gated switch, instant rollback — see that folder's README for the walkthrough) using docker-compose, which proves the mechanism but is not itself a production orchestrator. A real deployment still needs readiness/liveness probes wired to `/health` (or split into separate liveness vs. readiness checks — today `/health` conflates "is the process up" with "are all dependencies reachable," which is fine for `docker-compose` but wrong for k8s liveness probes, which should never depend on downstream services) and a real load balancer / orchestrator-native rolling or blue-green strategy (k8s Deployment/Argo Rollouts, an ALB with weighted target groups, etc.) in place of the nginx stand-in.
- **Backup/recovery**: the Postgres replica (ARCHITECTURE.md §7) is high-availability infrastructure, not a backup — it replicates mistakes (a bad `DELETE`) just as faithfully as good writes, and has no history. Postgres has no actual backup schedule (`pg_basebackup` snapshots, WAL archiving/PITR) configured; Elasticsearch has no snapshot policy. Production needs both, with tested restore procedures and a documented RPO/RTO. `POST /admin/reindex` (ARCHITECTURE.md §10) is a real recovery tool for the *Elasticsearch* side specifically (rebuild the index from Postgres), but Postgres itself — the actual source of truth — still needs its own backup story independent of replication.
- **Capacity planning & runbooks**: none exist yet; needed before an on-call rotation could operate this safely.

## Cost optimization (bonus)

Where the money actually goes at this scale is Elasticsearch nodes, Postgres compute, and whatever's running indexer-worker — so that's where the levers are:

- **indexer-worker on spot/preemptible instances.** It's stateless and every write is an idempotent upsert (ARCHITECTURE.md §5), so losing a node mid-batch just means Kafka redelivers to whoever picks up next. That's exactly the workload spot pricing is for, and it's usually 60-90% cheaper than on-demand.
- **Autoscale indexer-worker on consumer lag, not a fixed replica count.** A KEDA scaler watching the `search-indexer` group's lag means quiet periods don't pay for idle workers, and a bootstrap replay (which already has its own capped-concurrency topic, ARCHITECTURE.md §10) doesn't force scaling the live path with it.
- **Elasticsearch hot/warm/cold tiers.** Most queries hit recently-indexed documents. Older, rarely-searched documents can sit on cheaper storage-optimized nodes (or get moved to warm/cold tiers) instead of the same fast SSD-backed nodes serving live traffic — same data, much lower cost per GB for the tail of it.
- **Right-size shards instead of over-provisioning "to be safe."** §7's 3-shards-under-50GB math is there specifically so shard count tracks actual data volume rather than a padded guess — over-sharding means paying for coordination overhead on shards that are mostly empty.
- **Reserved/committed pricing for the steady-state baseline** (the Postgres primary, the always-on floor of Elasticsearch nodes), on-demand or autoscaled only for the bursty parts (read replicas under load, indexer-worker replicas during a backfill). Mixing commitment models to match the traffic shape, not defaulting to on-demand everywhere.
- **Lifecycle policies on backups** (§ above) — move Postgres WAL archives and Elasticsearch snapshots to infrequent-access/cold object storage after the first week or two instead of leaving everything on standard-tier storage indefinitely.

## SLA — achieving 99.95% availability

99.95% allows roughly 4.4 hours of downtime per year (~22 minutes/month). To credibly hit that:

1. **No single point of failure** in the critical read path — Elasticsearch is now a real 3-node cluster with tested failover (see `docs/SCALE_TEST.md`); Postgres has a replica but no *automatic* failover (promotion is still a manual `pg_ctl promote`). Multi-AZ nodes and automatic Postgres failover are the remaining prerequisite, not both stores — this is real, if partial, progress.
2. **Degrade, don't fail, on partial outages** — this is where the resilience work already done pays off: if Elasticsearch is down, `GET /documents/{id}` should keep working (it does, since it only reads Postgres). Moving semantic search onto Elasticsearch (ARCHITECTURE.md §9) removed the failure-domain independence keyword and semantic search used to have with a separate Qdrant deployment — today all three search modes share one dependency, so an ES outage takes down `keyword`, `semantic`, and `hybrid` together, not just one of them. That's an explicit trade-off from the Qdrant decision (simpler system, correlated failure) worth being able to name if asked, not an oversight — recovering independent failure domains would mean going back to two systems, which is exactly the cost §9 argues isn't justified for this system's actual shape.
3. **Deploys must not cause downtime** — `docs/blue_green/` proves the mechanism (health-gated nginx cutover, instant rollback); production needs the orchestrator-native version of the same idea (see Operations above), but a maintenance-window deploy model can't hit 99.95% either way.
4. **Fast detection** — the observability gaps above (tracing, alerting) directly limit how quickly a real incident would be caught and mitigated, which is the other half of the availability equation alongside redundancy.
