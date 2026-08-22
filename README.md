# Distributed Document Search Service

A multi-tenant document search service built for the take-home assessment: Postgres
(hash-partitioned by tenant, primary + streaming read replica) as system of record, a
transactional outbox feeding Kafka-driven async indexing into a real 3-node Elasticsearch
cluster (keyword/BM25 + native dense_vector/kNN for semantic search, single system, no
separate vector database), Redis for caching and rate limiting, and Resilience4j for
circuit-breaking/retries/bulkheading. Two independently-scalable Spring Boot services —
`search-api` (public REST) and `indexer-worker` (Kafka consumer, reads the replica) —
share entities/DTOs via `common`. **Real evidence at 2,000,000 documents** (not just
architecture claims) is in `docs/SCALE_TEST.md`, including a live Elasticsearch
node-failure/recovery test.

See `docs/ARCHITECTURE.md` for the full design (including the architectural trade-offs:
why Elasticsearch-native vectors over a dedicated vector database, the nested-vs-flattened
ACL query arrangement, why the primary/replica split), `docs/PRODUCTION_READINESS.md` for
what it would take to run this at 10M+ documents / 1000+ req/s / 99.95% availability, and
`docs/EXPERIENCE_SHOWCASE.md` for the real-experience section (template, not yet filled in).

## Quick start

Requires Docker + Docker Compose. Everything — Postgres primary + replica, Kafka (KRaft),
Redis, a 3-node Elasticsearch cluster, and both app services — runs via Compose (9
containers total):

```bash
docker compose up -d --build
```

Wait ~30-40s for all services to report healthy, then check:

```bash
curl -s http://localhost:8080/health | python3 -m json.tool
```

Once every dependency shows `"status": "UP"`, run the full walkthrough (create with an
ACL → async index → keyword/synonym/semantic/hybrid/faceted search → ACL filtering →
partial update → bootstrap reindex → tenant isolation → delete → error cases →
rate-limit burst):

```bash
bash docs/curl_examples.sh
```

Tear down (including both Postgres volumes, for a clean-slate rerun):

```bash
docker compose down -v
```

To reproduce the 2,000,000-document scale test (`docs/SCALE_TEST.md`) — takes ~10-15
minutes and several GB of disk, not part of the default startup:

```bash
python3 docs/scale_bulk_load.py 2000000 20 http://localhost:9200
bash docs/scale_search_benchmark.sh
```

## API summary

All endpoints except `/health`, `/version`, and `/admin/*` require a tenant,
supplied as the `X-Tenant-Id` header (preferred) or, if the header is absent,
a `?tenant=` query param — e.g. `GET /search?q=revenue&tenant=acme` works with
no header at all. Configured tenants: `acme`, `globex` (seeded by
`V1__init_schema.sql`).

| Method | Path | Description |
|---|---|---|
| `GET` | `/health` | Aggregated health of Postgres, Redis, Kafka, Elasticsearch |
| `POST` | `/documents` | Create a document (202, async indexing); optional `permissions: [{principalId, role}]` |
| `PATCH` | `/documents/{id}` | Partial update — title/content changes trigger a full reindex + re-embed, tags/permissions-only changes trigger a cheap partial ES update |
| `GET` | `/documents/{id}` | Fetch a document by id (tenant-scoped, reads the primary, 404 if not found/soft-deleted) |
| `DELETE` | `/documents/{id}` | Soft-delete a document (204) |
| `GET` | `/search?q=&mode=&tag=&visibleTo=&principalId=&role=&page=&size=` | Search; `mode` is `keyword` (default, BM25 + fuzzy + highlighting + synonyms), `semantic` (Elasticsearch-native kNN), or `hybrid` (reciprocal rank fusion, both legs run concurrently); every keyword/hybrid response includes `facets.tags`; `visibleTo=` is a cheap ACL filter, `principalId=`+`role=` is a precise (more expensive, `nested`-query) one — see ARCHITECTURE.md §8 |
| `POST` | `/admin/reindex` | Bootstrap/backfill: replay a tenant's documents through the indexing pipeline (recovery tool, not tenant-scoped) |
| `GET` | `/version` | Which deployment (blue/green) served the request |

Full request/response examples for every endpoint are in `docs/curl_examples.sh`.

## Bonus features

- **Advanced search**: fuzzy matching, highlighting, synonym expansion (custom analyzer),
  and typeahead-ready mapping (`title.autocomplete`), plus faceted search — `GET /search`
  returns tag facet counts and accepts `&tag=` to drill into one. See `docs/ARCHITECTURE.md` §8.
- **Blue-green deployment demo**: `docs/blue_green/` — nginx in front of two
  app instances, a health-gated cutover script, and a verified zero-downtime
  switch + instant rollback. Walkthrough and caveats in that folder's README.
- **Performance benchmarks**: `docs/benchmark.sh` load-tests keyword/semantic/
  hybrid/faceted search with real captured p50/p95/p99 numbers — see
  `docs/PERFORMANCE.md` for results and the (important) caveats about the
  single-laptop test environment.

## Architectural highlights (beyond the base assignment)

Extended past the base spec after a design review — see `docs/ARCHITECTURE.md` for the
full writeups (§ references below):

- **Real Postgres streaming replication** (§7) — a genuine `pg_basebackup`-based
  primary + async replica, not a placeholder. indexer-worker's per-event document fetch
  reads the replica; every write, and search-api's own strongly-consistent reads, go to
  the primary.
- **Native table partitioning** (§7) — `documents` is hash-partitioned by `tenant_id`,
  including the real Postgres constraint this ran into (every unique constraint on a
  partitioned table must include the partition key) and the trade-off made in response.
- **Thin events + an ActionType-driven indexing cost model** (§6) — Kafka events carry
  `{documentId, actionType}`, not document content; indexer-worker fetches current state
  itself, and skips recomputing the embedding entirely for tags/permissions-only changes.
- **Transactional outbox** (§2, §5) — the write and its outgoing event are atomic; closes
  the dual-write gap a direct-to-Kafka publish has.
- **Elasticsearch-native semantic search, not a second vector database** (§9) — a
  documented reversal of an earlier Qdrant-based design, including the concrete latency
  bug (sequential cross-system calls) that motivated it.
- **A deliberate nested-field cost trade-off** (§8) — per-document ACLs (`permissions`)
  mapped `nested` for correctness, paired with a flattened `viewerPrincipalIds` field so
  the common "can this principal see it" query stays cheap and only the rarer precise
  query pays the nested-query cost.
- **Bootstrap/backfill recovery path** (§10) — an admin endpoint that replays a tenant's
  documents through the real indexing pipeline, including a live-tested guard against
  resurrecting soft-deleted documents.
- **A real 3-node Elasticsearch cluster with bulkheading** (§3, §9) — not a single-node
  stand-in: shards genuinely distributed and load-balanced across nodes, plus a
  Resilience4j bulkhead capping concurrent Elasticsearch calls so a saturated search
  layer can't starve requests that don't even touch it.
- **Scale test at 2,000,000 documents** (`docs/SCALE_TEST.md`) — real bulk-load and
  search-latency evidence, real sizing math extrapolating to 10M+, and a live
  Elasticsearch node-kill/recovery test, all reported with an explicit "what this does
  NOT prove" section rather than overclaiming from a laptop-scale result.

## Project layout

```
common/                     JPA entities, Kafka event schema, tenant context, mock embedding service
search-api/                 Public REST service: writes, outbox, search, caching, rate limiting, admin/bootstrap, health
indexer-worker/             Kafka consumer (12-way concurrency): replica reads, Elasticsearch indexing, status updates
docker-compose.yml          Full local stack (Postgres primary + replica, Kafka, Redis, 3-node Elasticsearch, both services)
docker-compose.bluegreen.yml  Additive overlay for the blue-green demo (see docs/blue_green/)
docker/
  postgres-primary-init/    Replication-role setup, run once on primary's first boot
  postgres-replica/         pg_basebackup-based replica bootstrap entrypoint
docs/
  ARCHITECTURE.md          Design doc (data flow, storage/partitioning/replication, consistency, ACLs, MQ usage)
  PRODUCTION_READINESS.md  Scalability/resilience/security/observability/performance/ops/SLA analysis
  PERFORMANCE.md           Benchmark results at ~300 documents + methodology + caveats
  SCALE_TEST.md            Real evidence at 2,000,000 documents: latency, sizing math, node-failure test
  EXPERIENCE_SHOWCASE.md   Template for the real-experience write-ups (candidate to fill in)
  AI_USAGE_NOTE.md         Disclosure of how AI assistance was used to build this
  curl_examples.sh         End-to-end smoke test / usage examples
  benchmark.sh             Small-scale load test (seeds ~300 docs, runs ab, saves results)
  benchmark_results/       Raw ab output from the last small-scale benchmark run
  scale_bulk_load.py       Bulk-loads N synthetic documents directly into Elasticsearch
  scale_search_benchmark.sh  Load-tests GET /search against the bulk-loaded corpus
  scale_benchmark_results/  Raw ab output from the last large-scale benchmark run
  blue_green/              Blue-green deployment demo (nginx config, switch script, walkthrough)
```

## Tests

```bash
mvn test
```

Unit tests cover the rate limiter, cache-key hashing, and tenant resolution filter (11
tests, all passing). A Testcontainers-based integration test
(`DocumentWritePathIntegrationTest`) exercises the full write path against real
containers; it compiles and is correct but could not run in the sandbox this was built
in due to a Docker-Engine/docker-java version-negotiation issue unrelated to the
application code — see the Javadoc on that test and `docs/AI_USAGE_NOTE.md` for details.
The behavior it covers was verified instead via `docker compose` + `curl_examples.sh`
against real containers, including the replication and partitioning added in the
extended pass.
