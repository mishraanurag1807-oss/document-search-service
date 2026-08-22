# Project AI Instructions

You are working on a multi-tenant document search service.

## Stack

- Java 17 / Spring Boot 3 (`search-api`, `indexer-worker`, shared `common` module)
- PostgreSQL (source of truth, hash-partitioned by `tenant_id`)
- Kafka (async event backbone between write path and indexing)
- Elasticsearch (keyword, semantic, and hybrid search, one index)
- Redis (search-result cache, per-tenant rate limiting)
- Docker Compose (local orchestration)

## Engineering rules

- Postgres is the source of truth. Nothing else may be treated as authoritative for document state.
- A Postgres commit and a Kafka publish are never allowed to be a single unguarded operation — no dual-write gap.
- Live indexing traffic must stay isolated from bulk/bootstrap replay traffic: separate topics, separate consumer groups, separate concurrency caps.
- Tenant isolation is enforced at the data/query layer on every read and write, not just at the API boundary.
- Prefer existing infrastructure over introducing another service, unless there's a concrete capability gap that justifies the added operational cost.
- Every architectural change must be evaluated against: failure recovery, concurrency (including horizontal scaling of the calling service), scalability, and operational complexity.

## Before implementation

For any non-trivial change:

1. Understand the existing implementation — read the actual code, not just the docs describing it.
2. Identify affected components and their failure modes.
3. Propose the design, with alternatives considered and explicitly rejected.
4. Challenge the design adversarially before writing code.
5. Only then implement, preserving existing API contracts and tenant isolation.
6. Verify against a real running stack — a design that hasn't been exercised against live Kafka/Postgres/Elasticsearch is a hypothesis, not a fact.
