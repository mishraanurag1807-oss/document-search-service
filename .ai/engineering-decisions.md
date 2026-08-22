# Engineering Decision Log

Short-form log of the decisions reviewed in `architecture-review.md`, plus disposition of the gaps found in `adversarial-review.md`.

| Decision | Alternative(s) rejected | Key risk accepted | Status |
|---|---|---|---|
| Transactional outbox for the write path | Direct Kafka publish from the request thread; Debezium/CDC | At-least-once delivery; duplicates must be absorbed downstream, not prevented upstream | Implemented, live-tested |
| Separate Kafka topic + consumer group for bootstrap/replay | Shared topic with intra-group prioritization (not supported by Kafka); separate Kafka cluster per workload | Two topics to keep in sync operationally (partitions, DLTs) | Implemented, live-tested |
| Elasticsearch native `dense_vector`/kNN instead of a dedicated Qdrant deployment | Keep Qdrant specifically for vector search | Keyword, semantic, and hybrid search now share one failure domain | Implemented, reversed from the original plan mid-project |
| Explicit named `ConsumerFactory` beans for live and bootstrap paths | Relying on Spring Boot's autoconfigured default alongside a second explicit factory | None — this was a bug avoided, not a tradeoff | Implemented, caught before running |

## Gaps surfaced by the adversarial pass, not yet fixed

| Finding | Impact | Fix status |
|---|---|---|
| `OutboxRelay` has no row-level locking across horizontally-scaled instances | Duplicate Kafka publishes under multi-replica `search-api`; correctness unaffected (idempotent consumer) | Documented, not fixed |
| `publishOne` holds a Postgres transaction open across a blocking Kafka send | Reduced relay throughput and pool-exhaustion risk under Kafka latency; not visible at current test scale | Documented, not fixed |
| `BootstrapService.reindex()` has no per-page checkpoint or progress record | An operator can't tell how far a crashed recovery reindex actually got | Documented, not fixed |

These three are left as findings, not patched, so the Production Readiness analysis reflects what's actually been verified rather than what's been silently corrected out from under it.
