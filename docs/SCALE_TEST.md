# Scale Test: Evidence Toward the 10M+ Document / 500ms p95 / 1000+ req/s Targets

The assignment's production targets (10M+ documents, 1000+ concurrent searches/sec,
<500ms p95) cannot be literally reproduced on a laptop — this document is not a claim
that they were. What it is: real evidence at a meaningfully larger scale than the
~300-document functional tests elsewhere in this repo, real sizing math extrapolating
from that evidence to 10M+, and an honest account of what remains genuinely unverified.

## What changed to make this possible

Two real, structural changes, not just bigger test data:

1. **Elasticsearch went from single-node to a genuine 3-node cluster** (`docker-compose.yml`:
   `elasticsearch-1/2/3`, real `discovery.seed_hosts`/`cluster.initial_master_nodes`
   config, no `discovery.type: single-node` shortcut). The `documents` index is created
   with `number_of_shards: 3, number_of_replicas: 1` (`ElasticsearchIndexService.ensureIndex`),
   and both app services connect with all 3 node addresses (`ElasticsearchConfig`), so the
   client does real load-balancing/failover, not just talks to one box.
2. **Bulkheading** (`@Bulkhead(name = "elasticsearch")` on `ElasticsearchSearchService`,
   `resilience4j.bulkhead.instances.elasticsearch.max-concurrent-calls: 50`) caps how many
   request threads can simultaneously be blocked in an ES call — without this, a
   saturated ES under real concurrent load could eventually starve the entire shared
   Tomcat thread pool, including requests that don't even touch ES.

## Method

`docs/scale_bulk_load.py` indexed **2,000,000 documents directly into Elasticsearch**
via `_bulk`, matching the exact field shape `ElasticsearchIndexService` produces
(`tenantId`, `title`, `content`, `tags`, `permissions` (nested), `viewerPrincipalIds`,
`embedding`), spread across **20 synthetic tenants** (100,000 docs/tenant — a more
realistic multi-tenant shape than one tenant owning the whole corpus). This deliberately
bypasses the real write pipeline (`POST /documents` → outbox → Kafka → indexer-worker) —
that path is already verified correct at small scale in `curl_examples.sh`; the point
here is putting real volume behind the **search** layer specifically.

`docs/scale_search_benchmark.sh` then load-tested `GET /search` through the **real API**
(cache, bulkhead, tenant filter, the full stack) against one tenant's 100,000-document
share of the 2,000,000-document corpus.

## A real, illustrative finding along the way

`_cat/shards`/`_stats` reported **3,500,990** Lucene documents in the index, while
`_count` and `_search` (both authoritative for query results) correctly reported
**2,000,000** — confirmed three independent ways (the loader's own counter, `_count`,
and `_search` with `track_total_hits: true`). This was disk/shard accounting correctly
including **hidden nested child documents**: the synthetic generator gave documents an
average of ~0.75 `permissions` entries each, and Elasticsearch stores every nested
object as its own Lucene document alongside the parent (2,000,000 × 1.75 ≈ 3,500,000,
matching almost exactly). This is a live, concrete demonstration of the exact cost
`ARCHITECTURE.md` §8 describes in the abstract — nested fields really do increase the
number of Lucene documents a shard has to carry and search, not just in theory.

## Results

Cluster stayed `status: green`, all 6 shard copies active, throughout indexing and
querying — no relocations, no unassigned shards, at any point.

| Test | Requests | Concurrency | req/s | p50 | p95 | p99 | max |
|---|---|---|---|---|---|---|---|
| Cold single request (uncached) | 1 | 1 | — | 409ms (single measurement) | — | — | — |
| Keyword search, warm cache | 500 | 20 | 968 | 18ms | 39ms | 50ms | 63ms |
| Semantic search (kNN) | 300 | 10 | 407 | 7ms | 19ms | 29ms | **493ms** |
| Hybrid search | 300 | 10 | 457 | 9ms | 20ms | 27ms | **354ms** |
| Faceted search | 300 | 20 | 906 | 15ms | 26ms | 32ms | 106ms |
| ACL filter (`visibleTo`, flat field) | 200 | 20 | 475 | 24ms | 63ms | 84ms | 151ms |

Raw `ab` output: `docs/scale_benchmark_results/`.

## Reading these numbers honestly

- **Every p50/p95/p99 stays comfortably under the 500ms target**, even at 2,000,000
  documents / 20 tenants, on a single laptop. That's the headline result and it's real.
- **Two `max` outliers (493ms, 354ms) are worth naming, not hiding.** Both are single
  requests out of 300, and both are on the semantic/hybrid paths, which are also the
  paths doing the most CPU-bound work (kNN distance computation) on a system with 9
  containers — 3 ES nodes (512MB heap each), 2 Postgres instances, Kafka, Redis, 2
  Spring Boot apps, plus the `ab` client itself — sharing 4 CPU cores. That's consistent
  with occasional GC pauses or scheduling contention on shared hardware, not a
  structural flaw in the search path (the corresponding p99s — 29ms and 27ms — are
  fine; it's isolated tail events, not a shifted distribution). This would need
  re-verifying on dedicated hardware before treating it as fully explained rather than
  merely plausible.
- **Cold-uncached latency grew from ~60ms (300 docs) to 409ms (2M docs)** — a real,
  expected effect of real volume, and the honest reason a synthetic small-scale
  benchmark alone (`docs/PERFORMANCE.md`) would have been misleading on its own.
- **Correctness held throughout**: tenant isolation gave exactly the expected per-tenant
  counts, relevance ranking and highlighting looked sane on spot checks, and facet
  aggregation counts were self-consistent — scale didn't silently break anything
  functional.

## Sizing math: from 2M measured to 10M+ target

Real numbers from this run, not estimates:

- **Disk**: 2,000,000 documents (with nested permissions, embeddings, analyzed text) →
  2.87GB primary-shard storage (≈1.5KB/doc). At 10M documents: ≈15GB primaries, ≈30GB
  total with the current 1 replica — well inside a single reasonably-sized node's disk,
  and far under Elasticsearch's ~10-50GB-per-shard sizing guidance even at 3 shards
  (≈5GB/shard primaries at 10M). A real 10M-document production cluster would still
  want more shards than 3 (for query parallelism, not just storage), but storage alone
  isn't the constraint this measurement suggests it would be.
- **Throughput**: bulk indexing sustained ~4,400 docs/sec direct-to-ES on this 3-node,
  512MB-heap-per-node cluster. That's a floor, not a ceiling — production nodes would
  have real memory/CPU allocations, not a shared laptop's leftover capacity.
- **Query latency at 2M stayed near-flat relative to the 300-document baseline for
  p50/p95** (single-digit-to-tens of ms) — the expected behavior of a properly sharded
  inverted index (BM25 cost scales with matched-term postings-list length, not raw
  corpus size, once data is spread across shards sized for it) and HNSW-based kNN
  (sub-linear by design). That's the actual argument for why this *should* continue to
  hold toward 10M with proportionally more shards/nodes — not just "it should scale
  because it's Elasticsearch."

## Node failure — tested, not just claimed

`docker kill` on `elasticsearch-3` (holding a mix of primary and replica shards, per
the shard allocation table above) while the 2M-document index was live:

- **Search kept working immediately** — a real query against the same tenant returned
  a correct 200 with real results 5 seconds after the kill, served by the two
  surviving nodes' replica copies of the shards `elasticsearch-3` had been holding.
- **Cluster health correctly went `yellow`** (2/3 nodes, 2 unassigned replica shards,
  `active_shards_percent: 66.7%`) — accurately reflecting reduced redundancy, not
  silently hiding the degradation.
- **Restarting the node triggered automatic recovery**: it rejoined, ES began
  re-syncing the two missing replica shards (`initializing_shards: 2`), and the
  cluster returned to `green`/100% active shards within ~15 seconds, with zero
  manual intervention.

This is real evidence the replica shards aren't just configuration for show — they
provided actual, immediate failover.

## What this does NOT prove

- **Not 10M+ documents.** 2M is 20% of the target. Extrapolation math is not the same
  as measurement — see `PRODUCTION_READINESS.md` for what a proper load test at the
  real target would need (dedicated hardware, a client on separate infrastructure, a
  realistically-sized and realistically-distributed dataset, sustained multi-hour runs).
- **Not 1000+ concurrent searches/sec sustained.** The highest concurrency tested here
  was 20. `docs/benchmark.sh` separately showed raw throughput up to ~2,800 req/s at
  small scale, but that and this test have never been run together (high concurrency
  *and* high document volume, simultaneously) — that combination is where real
  contention would show up, and it hasn't been measured.
- **Not Postgres primary failure/failover** — the node-failure test above covered
  Elasticsearch specifically; killing the Postgres primary to verify what actually
  happens to in-flight writes and how promotion would work was not tested in this pass
  (and, per `PRODUCTION_READINESS.md`, isn't automatic today — it would need a manual
  `pg_ctl promote` or a failover manager not yet in place).
