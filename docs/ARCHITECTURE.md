# Architecture — Distributed Document Search Service

## 1. System overview

Two independently-scalable Spring Boot services share a `common` module (JPA entities, Kafka event schema, tenant context, the mock embedding generator):

- **search-api** — the public REST surface. Owns writes (validate → persist → write an outbox row, same transaction) and reads (cache → Elasticsearch, which now serves keyword, semantic, and hybrid search from a single index).
- **indexer-worker** — a Kafka consumer group that turns thin change-notification events into search-index updates (Elasticsearch), asynchronously and independently scalable from the API tier. Reads current document state from a Postgres **read replica**; writes (status flips) go to the **primary**.

```mermaid
flowchart LR
    client[Client] -->|X-Tenant-Id header| api[search-api]

    api -->|write + outbox row, same txn| pg[(Postgres primary<br/>system of record)]
    relay[OutboxRelay] -->|poll| pg
    relay -->|publish, source=LIVE| kafka[[Kafka<br/>document-events]]
    relay -->|publish, source=BOOTSTRAP| kafkab[[Kafka<br/>document-events-bootstrap]]
    api -->|cache-aside| redis[(Redis)]
    api -->|keyword/semantic/hybrid| es[(Elasticsearch<br/>text + dense_vector)]

    pg -->|streaming replication| replica[(Postgres replica)]

    kafka -->|consume, 12-way concurrency<br/>group: search-indexer| worker[indexer-worker]
    kafkab -->|consume, 2-way concurrency<br/>group: search-indexer-bootstrap| worker
    worker -->|fetch current state| replica
    worker -->|index / partial update| es
    worker -->|status update| pg
    worker -.->|exhausted retries| dlt[[document-events.DLT /<br/>document-events-bootstrap.DLT]]
```

Both services scale horizontally: search-api behind a load balancer (stateless — rate-limit counters and cache live in Redis, not in-process), indexer-worker by adding consumers to the `search-indexer` Kafka consumer group (bounded by the topic's partition count).

## 2. Data flow

**Write path** — `POST /documents` (and `PATCH /documents/{id}`):

```mermaid
sequenceDiagram
    participant C as Client
    participant A as search-api
    participant P as Postgres primary
    participant R as OutboxRelay
    participant K as Kafka
    participant W as indexer-worker
    participant PR as Postgres replica
    participant E as Elasticsearch

    C->>A: POST /documents (X-Tenant-Id)
    A->>P: INSERT document + INSERT outbox row (one transaction)
    A-->>C: 202 Accepted {id, status: PENDING}
    R->>P: poll document_outbox (every 500ms)
    R->>K: publish thin event {documentId, tenantId, actionType}
    R->>P: delete outbox row (after Kafka ack)
    K->>W: consume event
    W->>PR: SELECT current document + tags + permissions
    W->>E: full index (CREATE/CONTENT_UPDATED) or partial update (METADATA_UPDATED)
    W->>P: UPDATE status=INDEXED
    Note over W,K: on failure: retry x3 with backoff,<br/>then publish to DLT → status=FAILED
```

Why an outbox instead of publishing to Kafka directly from the request thread (what an earlier version of this did): a direct publish is two separate operations — the Postgres commit and the Kafka send — with no transaction spanning both. If the send fails after the commit, the document is durably `PENDING` with nothing that will ever retry it. Writing an outbox row in the *same* transaction as the document makes "the write happened" and "an event will eventually be published" atomic; `OutboxRelay` is the only thing that talks to Kafka on the write path, and it only deletes a row after Kafka accepts it. See §5 for how the relay's own failure mode stays correct.

**Search (read path)** — `GET /search?q=...&mode=...`:

```mermaid
sequenceDiagram
    participant C as Client
    participant A as search-api
    participant R as Redis
    participant E as Elasticsearch

    C->>A: GET /search?q=&mode=&tag=&visibleTo=&tenant
    A->>R: GET cache key (tenant:mode:query:filters:page:size)
    alt cache hit
        R-->>A: cached SearchResponse
    else cache miss
        alt mode=keyword (default)
            A->>E: bool query (must: multi_match, filter: tenantId + ACL filters)
        else mode=semantic
            A->>E: knn query (native dense_vector kNN, filter: tenantId + ACL filters)
        else mode=hybrid
            par concurrently
                A->>E: keyword leg
                A->>E: knn leg
            end
            Note over A: reciprocal rank fusion
        end
        A->>R: SET cache key (TTL 30s)
    end
    A-->>C: SearchResponse
```

## 3. Storage strategy

| Store | Role | Why |
|---|---|---|
| **PostgreSQL** | System of record for document metadata + tenant registry | Strong consistency for the write path and `GET /documents/{id}`; relational integrity between tenants and documents; mature operational tooling (backups, replicas, native partitioning). |
| **Elasticsearch** | Full-text search index *and* vector index | Purpose-built inverted index (BM25, fuzzy matching, highlighting, aggregations) plus native `dense_vector`/kNN support — one system for keyword, semantic, and hybrid search. See §9 for why this replaced a separate Qdrant deployment. Runs as a real 3-node cluster (3 shards × 1 replica, distributed and load-balanced across nodes — not a single-node stand-in); `docs/SCALE_TEST.md` has measured evidence at 2M documents including a live node-failure/recovery test. |
| **Redis** | Search-result cache + rate-limit counters | Sub-millisecond reads, TTL-based eviction, shared state across horizontally-scaled search-api replicas. |
| **Kafka** | Event backbone between write path and indexing | Durable, ordered (per-tenant, via partition key), replayable — decouples the write path's latency from indexing latency and absorbs indexing backpressure. |

## 4. API design

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/documents` | Create a document (returns 202, async indexing); optional `permissions: [{principalId, role}]` |
| `PATCH` | `/documents/{id}` | Partial update (title/content/tags/permissions, all optional) — see §6 for how the emitted event differs by what changed |
| `GET` | `/documents/{id}` | Retrieve document metadata + status (reads the **primary** — see §7) |
| `DELETE` | `/documents/{id}` | Soft-delete + remove from search index |
| `GET` | `/search?q=&mode=&tag=&visibleTo=&principalId=&role=&page=&size=` | Search — see §8 for the filter semantics |
| `POST` | `/admin/reindex` | Bootstrap/backfill: replay a tenant's documents (optionally time-windowed) through the outbox pipeline — see §10 |
| `GET` | `/health` | Aggregated dependency health |
| `GET` | `/version` | Which deployment (blue/green) served the request — see `docs/blue_green/` |

All endpoints except `/health`, `/version`, and `/admin/*` require `X-Tenant-Id`. `/admin/*` isn't tenant-scoped (an operator recovering a dropped index isn't acting as any one tenant) and in production would sit behind its own service-credential authz, not built here — see `PRODUCTION_READINESS.md`. Full request/response examples: [`curl_examples.sh`](curl_examples.sh).

## 5. Consistency model

- **Writes to Postgres are strongly consistent**: once `POST /documents` returns 202, `GET /documents/{id}` immediately reflects it (status `PENDING`) — reading the **primary**, not the replica (see §7).
- **The search index is eventually consistent**: a document is not searchable until indexer-worker processes its event — typically sub-second, bounded by outbox poll interval (500ms) + consumer lag.
- **`status=INDEXED` means "accepted," not "searchable this instant"**: Elasticsearch's default 1s `refresh_interval` means a write can be accepted before it's visible to the next query. `curl_examples.sh` adds a short buffer after the status check specifically to avoid flaking on this.
- **Outbox relay failure mode**: at-least-once delivery. If the relay crashes between a successful Kafka send and deleting the outbox row, the row gets republished on the next poll. This is safe because indexer-worker's writes are idempotent upserts keyed by document id — reprocessing the same event twice is a no-op. This whole write→index chain (Postgres write → outbox → Kafka → ES index → status flip, with retry+DLT as the failure branch) is, by name, a lightweight **choreographed saga**: each step proceeds on success, and the chain's compensating action on exhausted failure is `status=FAILED`, not a rollback of earlier steps (which, this being search-index building rather than a financial transaction, don't need compensating).

## 6. Thin events and the ActionType-driven index cost

`DocumentIndexEvent` carries `{documentId, tenantId, actionType, occurredAt}` — not the document's title/content/tags. This is deliberate, not a size optimization alone: a "fat" event carrying content directly can go stale if two updates to the same document race (an older queued event can overwrite a newer one). indexer-worker instead fetches *current* state from the replica when it processes the event, which is self-correcting regardless of event ordering. The cost is a Postgres read per event — which is exactly why that read goes to a replica, not the primary (§7).

`actionType` exists to let indexer-worker skip work it doesn't need:

| actionType | When | What indexer-worker does |
|---|---|---|
| `CREATE` / `CONTENT_UPDATED` | title or content changed | Full ES reindex, including recomputing the embedding |
| `METADATA_UPDATED` | only tags/permissions changed | Cheap ES **partial update** (`_update` doc-merge) — title, content, and the embedding vector are never touched |
| `DELETE` | soft-delete | Remove from ES |

A tags-only edit (e.g. re-labeling a document) never re-runs embedding computation or reindexes the analyzed text fields under this scheme — only `CONTENT_UPDATED` does. `BootstrapService` (§10) always emits `CONTENT_UPDATED`, since a recovery replay can't assume the ES document already exists to merge into.

## 7. Database: partitioning and read replica

**Partitioning**: `documents` is hash-partitioned by `tenant_id` (8 partitions). At 10M+ documents, a single unpartitioned table's indexes stop fitting comfortably in memory and autovacuum cost scales with total table size regardless of how narrow a query's tenant scope is; hash partitioning spreads rows (and their per-partition indexes) across physically separate tables, and every query already carries a `tenant_id` predicate, so the planner prunes to one partition per query for free.

Postgres requires the partition key to be part of *every* unique constraint on a partitioned table — not just the primary key, discovered directly when a plain `UNIQUE(id)` (added so child tables could FK to `id` alone) was rejected with "unique constraint on partitioned table must include all partitioning columns". The PK is therefore `(id, tenant_id)`. The JPA entity still maps `id` alone as its `@Id` (Hibernate's `ddl-auto=validate` checks column existence/types, not exact constraint shape, so this needed no Java-side change) — but it does mean `document_tags`/`document_permissions` can't have a simple `document_id REFERENCES documents(id)` FK (that would need a unique constraint on `id` alone). The fully-correct fix is a composite FK carrying `tenant_id` into every child row; skipped here because documents are only ever soft-deleted, never hard-deleted, so the `ON DELETE CASCADE` that FK would have provided is dead code in this system as it stands — `document_id` is a plain indexed column with referential integrity maintained at the application layer instead. See the migration file for the full comment.

**Read replica**: indexer-worker's thin-event fetch (§6) reads from a Postgres **streaming replica**, not the primary — real `pg_basebackup`-based async replication (see `docker/postgres-replica/entrypoint.sh`), not a placeholder. This is a deliberate CQRS-shaped split:

- **search-api's writes and its `GET /documents/{id}`** always go to the **primary** — the latter deliberately, because it must reflect a write that was just accepted with strong consistency; reading a replica there would reintroduce a staleness window on top of the one already accepted for search.
- **indexer-worker's status-flip writes** go to the primary (replicas are read-only by construction in Postgres — this is a real safety net, not just a limitation: a bug that tried to write to the replica fails loudly instead of corrupting anything).
- **indexer-worker's thin-event document fetch** goes to the **replica**, and is the one place in the system that deliberately tolerates replication lag — its whole job is already eventually-consistent index building, so a few extra milliseconds of lag on top of that doesn't change the system's consistency story. `DocumentEventConsumer.fetchSnapshot` retries with backoff if the replica hasn't caught up yet, absorbing ordinary lag instead of treating it as a poison message.

Implementation-wise, indexer-worker runs two separate `DataSource` beans (see `ReplicaDataSourceConfig`) — a `@Primary` one backing the existing JPA `DocumentRepository`, and a second, explicitly-qualified one backing a plain-JDBC `ReplicaDocumentReader`. This needed to be done carefully: several of Spring Boot's auto-configurations that depend on `DataSource` (`JdbcTemplateAutoConfiguration` among them) are conditioned on there being a single unambiguous candidate, and adding a second unqualified `DataSource` bean would have silently disabled them rather than erring loudly.

## 8. Search: modes, caching, and faceted/ACL filtering

- `GET /search` responses are cached in Redis, keyed by `sha256(tenantId:mode:query:tag:visibleTo:principalId:role:page:size)`, TTL 30s. No active invalidation on write — a conscious prototype simplification (see `PRODUCTION_READINESS.md`).
- **Faceted search**: every keyword/hybrid response includes `facets.tags` (an Elasticsearch terms aggregation), and `&tag=` filters into one value.
- **ACL filtering — the nested field trade-off**: `permissions` (`{principalId, role}` per grant) is mapped Elasticsearch `nested`, not a plain object array. A plain array would let `principalId=A&role=editor` incorrectly match a document where A only has `role=viewer` and some *other* principal has `role=editor` — Elasticsearch flattens object-array fields, losing the association between a principalId and its own role. `nested` keeps each grant as its own indexed unit, preserving that association — at a real cost: nested objects are stored as separate hidden Lucene documents joined back at query time, more expensive than a flat filter. The arrangement: a flattened top-level `viewerPrincipalIds` keyword field (deduped principalIds from all grants, any role) serves the *common* query — "can this principal see the document at all" — with a cheap term filter (`&visibleTo=`); the nested query on `permissions` is reserved for the *rarer*, precise query — "does this principal specifically have this exact role" (`&principalId=&role=`). Verified end-to-end: a viewer-only grant matches `visibleTo` but correctly fails a `role=editor` nested query for the same principal.
- **Semantic/hybrid search** hits Elasticsearch's native `knn` query against a `dense_vector` field — see §9.

## 9. Why Elasticsearch-native vectors instead of Qdrant

An earlier version of this system ran Qdrant alongside Elasticsearch for semantic search. Revisited under scrutiny: Elasticsearch 8.x+ has native `dense_vector` + kNN search, which meant running a second, dedicated vector database bought two real costs without a matching benefit here — two systems to operate/monitor/tune instead of one, and a concrete latency bug: the original hybrid-mode implementation called Elasticsearch and Qdrant *sequentially*, so hybrid latency was `keyword_latency + semantic_latency` instead of `max(keyword_latency, semantic_latency)`.

Qdrant (or any dedicated vector database) earns its keep when vector search needs to scale independently of text search at a very different QPS/resource profile, when a workload needs vector-DB-specific features Elasticsearch doesn't match as well, or when an organization already standardizes on it elsewhere. None of those apply to this system's actual shape, so semantic search now runs as a `knn` query against the same `documents` index, and `SearchOrchestrator.hybridSearch` fires the keyword and kNN legs concurrently (`CompletableFuture`s on a dedicated executor) rather than sequentially, closing the latency gap directly.

The mock embedding (`MockEmbeddingService`, unchanged) still applies — see §11.

Every Elasticsearch call from `ElasticsearchSearchService` also runs behind a Resilience4j **bulkhead** (`@Bulkhead(name = "elasticsearch")`, 50 concurrent calls), not just the circuit breaker/retry pair. The distinction matters: a circuit breaker reacts to a *failure-rate* threshold being crossed, but a struggling-not-yet-failing Elasticsearch can still let request threads pile up waiting on slow responses — with no bulkhead, enough of those could eventually consume the entire shared Tomcat thread pool, starving requests that never touch Elasticsearch at all (e.g. `GET /documents/{id}`, which only reads Postgres). The bulkhead caps that blast radius directly. `SearchOrchestrator` also had to make a deliberate choice about *how* overload signals surface: the single-mode `keyword`/`semantic` paths rethrow `BulkheadFullException`/`CallNotPermittedException` so the caller gets a real `503` (an empty result set with `200` would be indistinguishable from "genuinely no matches"), while `hybridSearch`'s per-leg fallback still swallows them to return best-effort partial results — a combinator that already tolerates one degraded leg by design gets to keep that behavior even under overload.

## 10. Bootstrap / backfill

`POST /admin/reindex` (`{tenantId, fromUpdatedAt?, toUpdatedAt?}`) replays every non-deleted document in the window through the outbox → Kafka → indexer-worker pipeline, rather than a bespoke recovery script. This is the answer to "the ES index got dropped," "a mapping changed," or "a bug corrupted some documents' index state" — there was previously no recovery path except manual SQL. It always emits `CONTENT_UPDATED` (forcing a full reindex, since a `METADATA_UPDATED` partial update would wrongly assume the ES document already exists), and explicitly skips soft-deleted documents — an earlier version didn't, and a live end-to-end test caught it: a bootstrap replay was resurrecting a deleted document into search results by reindexing it unconditionally. Both `BootstrapService` (skips at the source) and `DocumentEventConsumer` (checks `status` before indexing, regardless of caller) now guard against this — deliberate defense in depth, not redundancy.

It does **not** share document-events with live writes. `BootstrapService` tags every outbox row it writes with `source=BOOTSTRAP` (vs. the default `LIVE` for `DocumentService`'s create/update/delete), and `OutboxRelay` reads that tag to pick the topic: `LIVE` → `document-events`, `BOOTSTRAP` → `document-events-bootstrap`. A tenant-wide reindex can queue hundreds of thousands of rows in one call; without a separate topic those would land in the same partitions live traffic uses, and since a consumer processes a partition strictly in offset order, a huge replay would sit in front of (or get interleaved with) a real user's create/update, delaying it for as long as the backlog takes to drain. Splitting the topic isn't enough on its own — `indexer-worker` also runs the bootstrap topic under its own consumer group (`search-indexer-bootstrap`, separate from `search-indexer`) and its own listener container factory capped at 2 threads regardless of partition count (`KafkaConsumerConfig#bootstrapListenerContainerFactory`), so a backlog there can't consume the CPU or replica DB connections the live listener's 12 threads depend on either. Both groups' consumer lag are then independent metrics — an operator can watch a bootstrap replay drain without it ever showing up as (or getting "fixed" as) live-path lag. This is the same shape as running a low-priority SQS queue alongside a high-priority one instead of one shared queue; Kafka's unit of isolation is the topic (plus, here, the consumer group and thread pool on the receiving side) rather than a queue.

## 11. Kafka: partitioning and consumer concurrency

`document-events`, 12 partitions locally, keyed by `tenantId` (so one tenant's events are strictly ordered). indexer-worker runs with `ConcurrentKafkaListenerContainerFactory` concurrency set to the partition count — Spring spins up that many consumer threads in-process, one per partition. This is **partition-level** parallelism, which preserves the per-tenant ordering guarantee (a thread owns whole partitions, never interleaving two events for the same tenant); it's a different, safer choice than handing records from a single poll to a shared worker thread pool, which would need its own re-sharding by key to avoid breaking that guarantee. The single-partition DLT topic gets its own factory with concurrency=1, rather than sharing the main factory and idling 11 unused consumer threads.

12 partitions is a local demo number, not a production one. Sizing for the assignment's 1M+ events/sec target is `target_throughput / per_partition_throughput` — at a conservative ~5k msgs/sec/partition (small JSON messages, one consumer-side ES write per message) that's roughly 200 partitions, spread across a 3+ broker cluster (replication-factor 3, `min.insync.replicas` 2). See `PRODUCTION_READINESS.md` for the full sizing discussion.

Failed indexing attempts retry 3× with backoff, then land on `document-events.DLT` (or `document-events-bootstrap.DLT` for a failed bootstrap-sourced event), both consumed by the same DLT listener that marks the document `FAILED` in Postgres regardless of which topic it came from.

`document-events-bootstrap` runs 4 partitions locally (fewer than the live topic's 12 — this is low-priority background volume, not something sized for request-path throughput) and its own `search-indexer-bootstrap` consumer group, deliberately capped at 2 listener threads in `indexer-worker` — see §10.

## 12. Multi-tenancy approach

Enforced independently at every layer (defense in depth — a bug in any single layer doesn't leak data):

1. **Ingress**: `TenantResolutionFilter` validates `X-Tenant-Id` against the `tenants` table before any handler runs; missing/unknown/inactive tenants are rejected with 400/403.
2. **Postgres**: every repository method is tenant-scoped (`findByIdAndTenantId`, never a bare `findById` reachable from a controller); the hash-partitioning in §7 physically segments tenant data at the storage layer too.
3. **Elasticsearch**: every query has a mandatory `term` filter on `tenantId` — not optional, not added conditionally — applied identically across keyword, kNN, and hybrid modes.
4. **Rate limiting**: per-tenant, in Redis, so one noisy tenant can't starve others.

**Production hardening path** (not done in this prototype, called out here deliberately): Postgres row-level security (RLS) as a second, DB-enforced layer independent of application code; per-tenant Elasticsearch indices once tenant count/volume justifies the operational overhead.

## 13. Known limitations of the prototype (see also `PRODUCTION_READINESS.md`)

- **Embeddings are a deterministic mock** (SHA-256-seeded pseudo-random unit vector), not a real embedding model — it proves the indexing/query wiring end-to-end but similar text does not map to nearby vectors the way a real model would. Swapping in a real model is a drop-in replacement for `MockEmbeddingService`, used identically at index time and query time.
- Elasticsearch is a real 3-node cluster now (not single-node — see §3 and `docs/SCALE_TEST.md`), but both Postgres instances are still single-primary/single-replica with no automatic failover (`docker-compose.yml`; dev-only; no ES security either; Postgres replication is async, so a primary failure can lose the last few transactions not yet streamed, and promotion is a manual `pg_ctl promote`, not automatic).
- `/admin/reindex` has no authz — anyone who can reach search-api can trigger a reindex for any tenant. Noted in §4; not built (there's no authn/authz on this prototype at all yet — see `PRODUCTION_READINESS.md` → Security).
