# Architecture Review

Retrospective architect-pass review of this project's load-bearing design decisions, run under `skills/architecture-review/SKILL.md` against the actual implementation.

## 1. Write path: transactional outbox vs. direct Kafka publish

**Proposed design (rejected in review):** `search-api` publishes to Kafka directly from the request thread, right after the Postgres write commits.

**Why it was rejected:** a Postgres commit and a Kafka publish are two independent operations with no shared transaction. If the send fails after the commit — broker unreachable, timeout, partition unavailable — the document is durably `PENDING` in Postgres with nothing that will ever retry the publish. That's a silent, permanent dual-write gap, not a transient error.

**Alternatives considered:**
- Debezium / CDC reading the Postgres WAL directly. Closes the same gap, and does so even for writers that bypass the application entirely — but requires standing up Debezium + Kafka Connect, a heavier operational surface than this system's actual write volume justifies.
- Direct publish with a client-side retry loop. Doesn't survive a process crash between the Postgres commit and the retry loop completing; the retry state lives in memory, not durably.

**Recommendation:** transactional outbox. A `document_outbox` row is written in the *same* Postgres transaction as the document (`DocumentService`), so "the write happened" and "an event will eventually be published" become atomic. `OutboxRelay` is the only thing that talks to Kafka on the write path, polling every 500ms and deleting a row only after Kafka acknowledges. At-least-once delivery, made safe because indexer-worker's writes are idempotent upserts keyed by document id.

**Risks accepted:** at-least-once means duplicate delivery is possible (see adversarial review) and is explicitly relied upon to be a no-op downstream, not prevented upstream.

---

## 2. Bootstrap/replay isolation from live traffic

**Proposed design (rejected in review):** bootstrap/backfill reindex events flow through the same `document-events` topic and `search-indexer` consumer group as live writes.

**Why it was rejected:** a tenant-wide reindex can enqueue a large volume of events in a short window. Sharing a topic and consumer group means that volume competes for the same partitions and the same thread pool as real-time indexing — a bulk operation can add latency to a customer's live write becoming searchable, with no isolation between the two workload classes.

**Alternatives considered:**
- Priority/weighting within a single consumer group. Rejected — Kafka consumer groups don't support intra-group prioritization; a partition is owned by one consumer, full stop.
- A separate Kafka cluster per workload class. Rejected as disproportionate operational cost for what a topic-level split already solves.

**Recommendation:** two topics (`document-events`, `document-events-bootstrap`), two consumer groups (`search-indexer`, `search-indexer-bootstrap`), independently sized concurrency (bootstrap capped at 2 threads regardless of its topic's partition count, so a backfill can never claim more than a small, fixed share of indexer-worker's CPU and replica DB connections).

**Risks accepted:** two topics to keep in sync operationally (partition counts, DLTs); the tradeoff is judged worth it for the isolation guarantee.

---

## 3. Elasticsearch native vector search vs. a dedicated Qdrant deployment

**Proposed design (rejected in review):** a separate Qdrant service for semantic/vector search, alongside Elasticsearch for keyword search.

**Why it was rejected:** Elasticsearch's `dense_vector` field type with native kNN query support covers the same capability this system needs (semantic search over document embeddings) without a second system to run, size, and keep in sync with the same underlying document set. Running two search systems for one logical capability has no justification once the native option is confirmed sufficient.

**Alternatives considered:**
- Keep Qdrant for vector search specifically because it's purpose-built for it. Rejected — the actual query patterns needed (kNN, filtered by tenant and ACL) are fully covered by Elasticsearch's native support at this system's scale; Qdrant's specialization doesn't buy a capability that's otherwise missing.

**Recommendation:** one Elasticsearch index serving keyword (BM25/fuzzy/highlighting), semantic (kNN), and hybrid (reciprocal rank fusion of both) search.

**Risks accepted:** keyword and semantic search now share one failure domain instead of being independent — an Elasticsearch outage takes down all three modes together. Documented explicitly in the Production Readiness analysis rather than left implicit.

---

## 4. Kafka consumer factory wiring (live vs. bootstrap)

**Proposed design (rejected before it shipped):** add a second `ConsumerFactory` bean for the bootstrap consumer group, relying on Spring Boot's autoconfigured default `ConsumerFactory` for the live path as before.

**Why it was rejected:** Spring Boot's autoconfigured `ConsumerFactory` is conditioned on `@ConditionalOnMissingBean` — the moment a second, explicitly-defined `ConsumerFactory` bean exists in the context, Spring Boot's own default backs off entirely. The live listener, which had been relying on that implicit bean, would silently lose its consumer factory with no compile-time signal.

**Recommendation:** define both factories explicitly and by name (`liveConsumerFactory`, `bootstrapConsumerFactory`), wired to their respective listener container factories via `@Qualifier`, so neither depends on Spring Boot's implicit default.

**How this was caught:** by reasoning through Spring Boot's bean-resolution order before running the code, not by a runtime failure — the failure mode here (a listener silently wired to nothing) would not have been obvious from a stack trace, so catching it required understanding the framework's conditional-bean mechanics up front.
