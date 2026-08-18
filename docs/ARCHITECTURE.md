# Architecture — Distributed Document Search Service

## 1. System overview

Two independently-scalable Spring Boot services share a `common` module (JPA entities, Kafka event schema, tenant context, the mock embedding generator):

- **search-api** — the public REST surface. Owns writes (validate → persist → publish) and reads (cache → Elasticsearch/Qdrant).
- **indexer-worker** — a Kafka consumer group that turns write events into search-index updates (Elasticsearch + Qdrant), asynchronously and independently scalable from the API tier.

```mermaid
flowchart LR
    client[Client] -->|X-Tenant-Id header| api[search-api]

    api -->|write path| pg[(PostgreSQL<br/>system of record)]
    api -->|publish event| kafka[[Kafka<br/>document-events]]
    api -->|cache-aside| redis[(Redis)]
    api -->|keyword search| es[(Elasticsearch)]
    api -->|semantic search| qdrant[(Qdrant)]

    kafka -->|consume| worker[indexer-worker]
    worker -->|index| es
    worker -->|upsert vector| qdrant
    worker -->|status update| pg
    worker -.->|exhausted retries| dlt[[document-events.DLT]]
```

Both services scale horizontally: search-api behind a load balancer (stateless — rate-limit counters and cache live in Redis, not in-process), indexer-worker by adding consumers to the `search-indexer` Kafka consumer group (bounded by the topic's partition count, 6 by default).

## 2. Data flow

**Indexing (write path)** — `POST /documents`:

```mermaid
sequenceDiagram
    participant C as Client
    participant A as search-api
    participant P as Postgres
    participant K as Kafka
    participant W as indexer-worker
    participant E as Elasticsearch
    participant Q as Qdrant

    C->>A: POST /documents (X-Tenant-Id)
    A->>P: INSERT document (status=PENDING)
    A->>K: publish DocumentIndexEvent (key=tenantId)
    A-->>C: 202 Accepted {id, status: PENDING}
    K->>W: consume event
    W->>E: index document (tenantId filter field)
    W->>Q: upsert embedding (payload.tenantId)
    W->>P: UPDATE status=INDEXED
    Note over W,K: on failure: retry x3 with backoff,<br/>then publish to DLT → status=FAILED
```

The client gets an immediate 202 once Postgres durably has the document; indexing into the search layer happens after, typically within a second under normal load.

**Search (read path)** — `GET /search?q=...`:

```mermaid
sequenceDiagram
    participant C as Client
    participant A as search-api
    participant R as Redis
    participant E as Elasticsearch
    participant Q as Qdrant

    C->>A: GET /search?q=&mode=&tenant
    A->>R: GET cache key (tenant:mode:query:page:size)
    alt cache hit
        R-->>A: cached SearchResponse
    else cache miss
        alt mode=keyword (default)
            A->>E: bool query (must: multi_match, filter: term tenantId)
        else mode=semantic
            A->>Q: vector search, filter payload.tenantId
        else mode=hybrid
            A->>E: keyword leg
            A->>Q: semantic leg
            Note over A: reciprocal rank fusion
        end
        A->>R: SET cache key (TTL 30s)
    end
    A-->>C: SearchResponse
```

## 3. Storage strategy

| Store | Role | Why |
|---|---|---|
| **PostgreSQL** | System of record for document metadata + tenant registry | Strong consistency for the write path and `GET /documents/{id}`; relational integrity between tenants and documents; mature operational tooling (backups, replicas). |
| **Elasticsearch** | Full-text search index | Purpose-built inverted index, BM25 relevance, fuzzy matching, highlighting, horizontal sharding for 10M+ documents. |
| **Qdrant** | Vector index for semantic search | Purpose-built ANN index (HNSW), payload filtering for tenant isolation, decoupled from the keyword engine so either can be swapped independently. |
| **Redis** | Search-result cache + rate-limit counters | Sub-millisecond reads, TTL-based eviction, shared state across horizontally-scaled search-api replicas. |
| **Kafka** | Event backbone between write path and indexing | Durable, ordered (per-tenant, via partition key), replayable — decouples the write path's latency from indexing latency and absorbs indexing backpressure. |

This is intentionally polyglot: each store does the one thing it's best at, rather than forcing Postgres to also be the search engine (its full-text search doesn't scale relevance/ranking the way a dedicated engine does at this document volume) or forcing Elasticsearch to be the transactional source of truth (it isn't ACID and isn't the right place to enforce referential integrity).

## 4. API design

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/documents` | Index a new document (returns 202, async indexing) |
| `GET` | `/search?q=&mode=&tag=&page=&size=` | Search (`mode`: `keyword` default, `semantic`, `hybrid`); fuzzy matching + highlighting on the keyword path; `tag` drills into a facet value; response always includes `facets.tags` counts (see below) |
| `GET` | `/documents/{id}` | Retrieve document metadata + status |
| `DELETE` | `/documents/{id}` | Soft-delete + remove from search index |
| `GET` | `/health` | Aggregated dependency health (Postgres, Redis, Elasticsearch, Kafka, Qdrant) |
| `GET` | `/version` | Which deployment (blue/green) served the request — see `docs/blue_green/` |

All endpoints except `/health` and `/version` require `X-Tenant-Id`. Full request/response examples: [`curl_examples.sh`](curl_examples.sh).

**Faceted search**: every keyword/hybrid `GET /search` response includes a `facets.tags` array (`{value, count}` per tag, from an Elasticsearch terms aggregation over the query's matched set), and an optional `&tag=` param filters results to just that facet value — the standard facet-then-drill-down pattern. Semantic-only search has no facets (Qdrant isn't queried for aggregate tag counts here; out of scope for the mock-embedding prototype).

## 5. Consistency model

- **Writes to Postgres are strongly consistent**: once `POST /documents` returns 202, `GET /documents/{id}` immediately reflects it (status `PENDING`).
- **The search index is eventually consistent**: a document is not searchable until indexer-worker processes its Kafka event — typically sub-second, bounded by consumer lag. This is a deliberate trade-off: synchronous dual-writes to Postgres *and* Elasticsearch in the request path would tie search-api's write latency to Elasticsearch's, and a partial failure (Postgres commits, ES write fails) would leave the two stores silently inconsistent with no recovery path. The async pipeline makes that failure mode explicit (`status=FAILED`, message on the DLT) instead of invisible.
- **`status=INDEXED` means "accepted," not "searchable this instant"**: indexer-worker calls Elasticsearch's index API, then Qdrant's, then flips the Postgres status — all three of those steps can complete faster than Elasticsearch's default 1s `refresh_interval`, so a query fired in the same instant `status` flips to `INDEXED` can still miss the document for up to ~1s. (Qdrant has no equivalent delay — points are searchable immediately after upsert — which is why `mode=semantic`/`hybrid` can find a document that `mode=keyword` briefly can't.) A production system with a tighter freshness requirement would either poll/query with `refresh=wait_for` on the specific write (throughput cost, only for cases that need it) or treat "indexed" purely as a write-acceptance signal and let clients tolerate the sub-second staleness window, which is what this prototype does — `curl_examples.sh` adds a short buffer after the status check specifically to avoid flaking on this.
- **Trade-off accepted**: a document is briefly invisible to search after creation. For a search product this is normal (every major search engine works this way); it would not be acceptable for, e.g., a payments ledger.

## 6. Caching strategy

- `GET /search` responses are cached in Redis, keyed by `sha256(tenantId:mode:query:tag:page:size)`, TTL 30s (`app.search-cache.ttl-seconds`).
- **No active invalidation on write** — a newly indexed document may not appear in a cached search result for up to the TTL window. This is a conscious prototype simplification; production hardening would add either a short TTL tuned to the freshness SLA (current approach) or tenant-scoped cache-key versioning bumped on write (more complex, avoids any staleness window).
- Rate-limit counters also live in Redis (see §7) — a separate concern from search caching but the same store, since both want sub-millisecond shared state across replicas.

## 7. Multi-tenancy approach

Enforced independently at every layer (defense in depth — a bug in any single layer doesn't leak data):

1. **Ingress**: `TenantResolutionFilter` validates `X-Tenant-Id` against the `tenants` table before any handler runs; missing/unknown/inactive tenants are rejected with 400/403.
2. **Postgres**: every repository method is tenant-scoped (`findByIdAndTenantId`, never a bare `findById` reachable from a controller).
3. **Elasticsearch**: every query has a mandatory `term` filter on `tenantId` — not optional, not added conditionally.
4. **Qdrant**: every vector search has a mandatory payload filter on `tenantId`.
5. **Rate limiting**: per-tenant, in Redis, so one noisy tenant can't starve others.

**Production hardening path** (not done in this prototype, called out here deliberately): Postgres row-level security (RLS) policies as a second enforcement layer independent of application code; per-tenant Elasticsearch indices (or index-per-tenant-tier) once tenant count/volume justifies the operational overhead, trading isolation strength for operational simplicity at the current single-shared-index approach.

## 8. Message queue usage

Kafka topic `document-events` (6 partitions, keyed by `tenantId` so one tenant's events are strictly ordered). Used for exactly one thing: decoupling the write path from indexing. `indexer-worker` runs as consumer group `search-indexer`; adding replicas increases indexing throughput up to the partition count. Failed indexing attempts retry 3× with backoff, then land on `document-events.DLT`, which a second listener consumes to mark the document `FAILED` in Postgres — so a poison message degrades one document's status instead of blocking the partition indefinitely.

## 9. Known limitations of the prototype (see also `PRODUCTION_READINESS.md`)

- **Qdrant embeddings are a deterministic mock** (SHA-256-seeded pseudo-random unit vector), not a real embedding model — it proves the indexing/query wiring end-to-end but similar text does not map to nearby vectors the way a real model would. Swapping in a real model (hosted API or local sentence-transformers) is a drop-in replacement for `MockEmbeddingService`.
- Elasticsearch and Qdrant run single-node in `docker-compose.yml` (dev-only; no security, no replicas).
- No outbox pattern for the Postgres→Kafka publish — if the Kafka publish fails after the Postgres commit, the document stays `PENDING` until manually replayed (a transactional outbox with a relay poller is the standard production fix, noted but not implemented here for scope).
