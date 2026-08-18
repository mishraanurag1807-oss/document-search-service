# Distributed Document Search Service

A multi-tenant document search service built for the take-home assessment: Postgres as
system of record, async Kafka-driven indexing into Elasticsearch (keyword/BM25) and
Qdrant (semantic), Redis for caching and rate limiting, and Resilience4j for
circuit-breaking/retries. Two independently-scalable Spring Boot services — `search-api`
(public REST) and `indexer-worker` (Kafka consumer) — share entities/DTOs via `common`.

See `docs/ARCHITECTURE.md` for the full design, `docs/PRODUCTION_READINESS.md` for what
it would take to run this at 10M+ documents / 1000+ req/s / 99.95% availability, and
`docs/EXPERIENCE_SHOWCASE.md` for the real-experience section (template, not yet filled in).

## Quick start

Requires Docker + Docker Compose. Everything — Postgres, Kafka (KRaft), Redis,
Elasticsearch, Qdrant, and both app services — runs via Compose:

```bash
docker compose up -d --build
```

Wait ~30-40s for all services to report healthy, then check:

```bash
curl -s http://localhost:8080/health | python3 -m json.tool
```

Once every dependency shows `"status": "UP"`, run the full walkthrough (create → async
index → keyword/semantic/hybrid search → tenant isolation → delete → error cases →
rate-limit burst):

```bash
bash docs/curl_examples.sh
```

Tear down (including the Postgres volume, for a clean-slate rerun):

```bash
docker compose down -v
```

## API summary

All endpoints except `/health` require an `X-Tenant-Id` header. Configured tenants:
`acme`, `globex` (seeded by `V1__init_schema.sql`).

| Method | Path | Description |
|---|---|---|
| `GET` | `/health` | Aggregated health of Postgres, Redis, Kafka, Elasticsearch, Qdrant |
| `POST` | `/documents` | Create a document (202, persisted to Postgres, indexing happens async) |
| `GET` | `/documents/{id}` | Fetch a document by id (tenant-scoped, 404 if not found/soft-deleted) |
| `DELETE` | `/documents/{id}` | Soft-delete a document (204) |
| `GET` | `/search?q=&mode=&tag=&page=&size=` | Search; `mode` is `keyword` (default, BM25 + fuzzy + highlighting), `semantic` (Qdrant), or `hybrid` (reciprocal rank fusion); every keyword/hybrid response includes `facets.tags` counts, and `tag=` drills into one |
| `GET` | `/version` | Which deployment (blue/green) served the request |

Full request/response examples for every endpoint, including error cases and the
rate-limit burst test, are in `docs/curl_examples.sh`.

## Bonus features

- **Advanced search**: fuzzy matching (typo tolerance) and result highlighting on
  every keyword search, plus faceted search — `GET /search` returns tag facet
  counts and accepts `&tag=` to drill into one. See `docs/ARCHITECTURE.md` §4.
- **Blue-green deployment demo**: `docs/blue_green/` — nginx in front of two
  app instances, a health-gated cutover script, and a verified zero-downtime
  switch + instant rollback. Walkthrough and caveats in that folder's README.
- **Performance benchmarks**: `docs/benchmark.sh` load-tests keyword/semantic/
  hybrid/faceted search with real captured p50/p95/p99 numbers — see
  `docs/PERFORMANCE.md` for results and the (important) caveats about the
  single-laptop test environment.

## Project layout

```
common/                     JPA entities, Kafka event DTOs, tenant context, mock embedding service
search-api/                 Public REST service: writes, search, caching, rate limiting, health
indexer-worker/             Kafka consumer: indexes into Elasticsearch + Qdrant, updates status
docker-compose.yml          Full local stack
docker-compose.bluegreen.yml  Additive overlay for the blue-green demo (see docs/blue_green/)
docs/
  ARCHITECTURE.md          Design doc (data flow, storage, consistency, caching, multi-tenancy, MQ usage)
  PRODUCTION_READINESS.md  Scalability/resilience/security/observability/performance/ops/SLA analysis
  PERFORMANCE.md           Benchmark results + methodology + caveats
  EXPERIENCE_SHOWCASE.md   Template for the real-experience write-ups (candidate to fill in)
  AI_USAGE_NOTE.md         Disclosure of how AI assistance was used to build this
  curl_examples.sh         End-to-end smoke test / usage examples
  benchmark.sh             Load test (seeds data, runs ab, saves results)
  benchmark_results/       Raw ab output from the last benchmark run
  blue_green/              Blue-green deployment demo (nginx config, switch script, walkthrough)
```

## Tests

```bash
mvn test
```

Unit tests cover the rate limiter, cache-key hashing, and tenant resolution filter (9
tests, all passing). A Testcontainers-based integration test
(`DocumentWritePathIntegrationTest`) exercises the full write path against real
containers; it compiles and is correct but could not run in the sandbox this was built
in due to a Docker-Engine/docker-java version-negotiation issue unrelated to the
application code — see the Javadoc on that test and `docs/AI_USAGE_NOTE.md` for details.
The behavior it covers was verified instead via `docker compose` + `curl_examples.sh`
against real containers.
