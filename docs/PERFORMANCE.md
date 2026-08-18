# Performance Benchmark

Real numbers captured from `docs/benchmark.sh` run against the actual running
prototype (`docker compose up`) — not projections. Read the caveats below
before treating any of this as an SLA claim.

## Environment (important caveat)

Single MacBook (16GB RAM, arm64), running the entire stack — Postgres,
Kafka, Elasticsearch, Redis, Qdrant, both Spring Boot services — **and** the
benchmark client (`ab`), all on one machine, sharing one CPU/disk/network.
This is not representative of production hardware with dedicated, properly
sized nodes and a client on a separate box. Treat these as a sanity check
that the design works and a rough shape of the numbers, not a capacity plan.
`docs/PRODUCTION_READINESS.md` → Performance section describes what a real
load test against the assignment's 500ms p95 / 1000 req/s target requires.

## Method

`docs/benchmark.sh`: seeds 300 documents into a dedicated `benchmark` tenant
(high rate limit — see `V2__seed_benchmark_tenant.sql` — so the rate limiter,
which is already covered by its own unit tests and `curl_examples.sh`, isn't
what's being measured here), waits for async indexing to catch up, then uses
ApacheBench (`ab`, ships with macOS) to load-test `GET /search` across the
keyword/semantic/hybrid/faceted modes.

## A note on "Failed requests" in the raw ab output

`docs/benchmark_results/*.txt` shows `Failed requests: 299` on three of the
five runs. This is **not** a real failure — every run shows `Complete
requests` equal to the full request count and zero non-2xx responses
(`Connect: 0, Receive: 0, Exceptions: 0`). `ab` flags a request as "failed"
whenever its response body length differs from the very first response's
length, and our `SearchResponse` JSON includes a `"cached": true/false`
field — the one-byte difference between `false` (miss, request #1) and
`true` (every subsequent cache hit) is exactly what `ab` is flagging. It's a
quirk of `ab`'s naive comparator, not an application defect — confirmed by
manually diffing repeated responses byte-for-byte outside of `ab`.

## Results

All latencies in milliseconds, from `ab`'s percentile distribution.

| Test | Requests | Concurrency | req/s | p50 | p95 | p99 | max |
|---|---|---|---|---|---|---|---|
| Cold single request (uncached) | 1 | 1 | — | 68.6ms (single measurement) | — | — | — |
| Keyword search, warm cache | 500 | 20 | 1,881 | 10ms | 17ms | 23ms | 25ms |
| Semantic search (Qdrant) | 300 | 10 | 1,710 | 5ms | 9ms | 12ms | 13ms |
| Hybrid search (RRF fusion) | 300 | 10 | 1,379 | 5ms | 9ms | 11ms | 64ms |
| Faceted search (tag filter + aggregation) | 300 | 20 | 2,670 | 6ms | 9ms | 10ms | 22ms |

## Reading these numbers

- **Cache works as designed**: a single uncached keyword search took 68.6ms
  (real Elasticsearch query + JVM/network round trip); the warm-cache p50
  under concurrent load was 10ms — the Redis cache-aside layer is doing real
  work, not just adding overhead.
- **Hybrid is the most expensive mode**, as expected — it does a full
  Elasticsearch query *and* a full Qdrant query per request, then fuses
  in-process. Its p50/p95 are close to semantic-alone, but its max (64ms)
  is the highest of the four, consistent with occasionally waiting on the
  slower of two independent downstream calls.
- **Semantic search being faster than keyword at p50** is a mock-embedding
  artifact, not a general claim about vector vs. BM25 search — Qdrant here
  is searching 32-dimensional deterministic pseudo-vectors over ~300 points
  (trivial), while Elasticsearch is doing real analyzed-text BM25 scoring.
  See `docs/ARCHITECTURE.md` for the mock-embedding caveat.
- **These are single-node, low-cardinality numbers** (300 documents, one ES
  shard, one Qdrant node). They say nothing about behavior at the
  assignment's 10M+ document target — that requires the sharding/replication
  work described in `docs/PRODUCTION_READINESS.md` → Scalability, plus a
  real multi-client load test against a properly sized cluster.

Raw `ab` output for every run is in `docs/benchmark_results/`.
