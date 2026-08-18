# Performance Benchmark

Real numbers captured from `docs/benchmark.sh` run against the actual running
prototype (`docker compose up`) — not projections. Read the caveats below
before treating any of this as an SLA claim.

## Environment (important caveat)

Single MacBook (16GB RAM, arm64), running the entire stack — Postgres primary
+ replica, Kafka, Elasticsearch, Redis, both Spring Boot services — **and**
the benchmark client (`ab`), all on one machine, sharing one CPU/disk/network.
This is not representative of production hardware with dedicated, properly
sized nodes and a client on a separate box. Treat these as a sanity check
that the design works and a rough shape of the numbers, not a capacity plan.
`docs/PRODUCTION_READINESS.md` → Performance section describes what a real
load test against the assignment's 500ms p95 / 1000 req/s target would
require.

These numbers reflect the current architecture — Elasticsearch-native
`dense_vector`/kNN for semantic search (no separate Qdrant deployment; see
`docs/ARCHITECTURE.md` §9) and a Postgres primary + streaming replica. An
earlier run of this same benchmark against a Qdrant-based semantic search
path is not reproduced here since that architecture no longer exists in
this codebase.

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
| Cold single request (uncached) | 1 | 1 | — | 59.1ms (single measurement) | — | — | — |
| Keyword search, warm cache | 500 | 20 | 1,399 | 12ms | 32ms | 40ms | 43ms |
| Semantic search (Elasticsearch kNN) | 300 | 10 | 1,706 | 4ms | 10ms | 16ms | 24ms |
| Hybrid search (RRF fusion, concurrent legs) | 300 | 10 | 1,465 | 4ms | 7ms | 10ms | 72ms |
| Faceted search (tag filter + aggregation) | 300 | 20 | 2,779 | 5ms | 8ms | 12ms | 27ms |

## Reading these numbers

- **Cache works as designed**: a single uncached keyword search took 59ms
  (real Elasticsearch query + JVM/network round trip); the warm-cache p50
  under concurrent load was 12ms — the Redis cache-aside layer is doing real
  work, not just adding overhead.
- **Semantic search is now genuinely fast and low-variance** (p50 4ms, p99
  16ms) — it's a single Elasticsearch kNN query against a 32-dimensional
  mock-embedding index of ~300 points (trivial for HNSW), not a
  cross-system call. That's a real, measurable benefit of moving off a
  second vector database for this workload, though it's also partly a
  mock-embedding artifact at this tiny scale (see below).
- **Hybrid's p50 is lower than plain keyword's warm-cache p50** here (4ms
  vs. 12ms) — resist reading that as "hybrid is faster than keyword," it
  isn't algorithmically; the keyword-warm-cache run used concurrency 20
  against concurrency 10 for hybrid, and lower concurrency alone plausibly
  explains most of that gap on shared laptop hardware. What *is* a fair,
  load-bearing comparison: hybrid's max (72ms) is the highest of the four
  tests, consistent with occasionally waiting on the slower of its two
  concurrent Elasticsearch calls (keyword + kNN) — that tail cost is real
  and expected, even though the two legs run concurrently rather than
  sequentially (the fix described in ARCHITECTURE.md §9).
- **These are single-node, low-cardinality numbers** (300 documents, one ES
  shard). They say nothing about behavior at the assignment's 10M+ document
  target — that requires the sharding/replication work described in
  `docs/PRODUCTION_READINESS.md` → Scalability, plus a real multi-client
  load test against a properly sized cluster.

Raw `ab` output for every run is in `docs/benchmark_results/`.
