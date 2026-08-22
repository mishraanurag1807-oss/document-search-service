# Adversarial Review

Run under `skills/adversarial-review/SKILL.md` against the current implementation. These are real gaps found by reading the actual code (`OutboxRelay.java`, `DocumentOutboxRepository.java`, `BootstrapService.java`), not hypothetical concerns — none of them were previously documented in `ARCHITECTURE.md` or `PRODUCTION_READINESS.md`, and none of them have been fixed as part of this pass, per the constraint of reviewing without touching the implementation.

## Finding 1: OutboxRelay has no row-level locking across instances

**Failure scenario:** `search-api` is scaled to two or more replicas (the architecture explicitly claims this is supported — see `ARCHITECTURE.md` §1, "stateless, scales horizontally"). Every replica runs its own `@Scheduled` `OutboxRelay.relay()` on the same 500ms interval, independently.

**Why it happens:** `DocumentOutboxRepository.findBatch()` is a plain `SELECT ... ORDER BY occurred_at ASC` with no `SELECT ... FOR UPDATE SKIP LOCKED` and no claim/lease mechanism. Two replicas polling in the same window can both fetch the same row and both call `publishOne()` on it concurrently.

**Impact:** benign at the data layer — indexer-worker's writes are idempotent upserts, so a duplicate `DocumentIndexEvent` doesn't corrupt anything. But it means: duplicate Kafka messages (extra partition throughput consumed for no reason), duplicate `outboxRepository.delete(entry)` calls (the second is a no-op, not an error, but it's still wasted work), and duplicate log lines that would read as alarming ("why did we index this twice?") to anyone debugging without knowing this gap exists. At real horizontal scale, this is many duplicate publishes per second, not a rare edge case.

**Recommended fix:** `SELECT ... FOR UPDATE SKIP LOCKED` in `findBatch`, or a claimed-by/lease-expiry column, so each row is owned by exactly one relay instance per poll.

## Finding 2: publishOne holds a Postgres transaction open across a synchronous network call

**Failure scenario:** Kafka is reachable but slow (broker under load, network latency, a partition leader election in progress) — not down, just slow.

**Why it happens:** `publishOne` is annotated `@Transactional` and its body calls `kafkaTemplate.send(...).get()` — a *blocking* call — before the method returns and the transaction commits (deleting the outbox row). The Postgres transaction, and whatever connection-pool resource and row-level state it holds, stays open for the full duration of the Kafka round-trip, not just the duration of the actual database work.

**Impact:** under sustained Kafka latency, this extends how long each `publishOne` call holds a pooled Postgres connection, directly reducing how many outbox rows a single relay instance can drain per second and, at extreme latency, contributing to connection-pool exhaustion for anything else sharing that pool. It's not visible at all under the conditions this project has actually been tested at (local Kafka, sub-millisecond latency), which is exactly why it hadn't surfaced before this pass.

**Recommended fix:** do the Kafka send outside the Postgres transaction (fire the send, wait for the ack, *then* open a short transaction just to delete the row), or use `kafkaTemplate.send(...)`'s async callback instead of blocking `.get()` inside the transactional method.

## Finding 3: BootstrapService.reindex() has no checkpointing across pages

**Failure scenario:** an operator triggers `POST /admin/reindex` for a tenant with a large document count spanning many 200-document pages. The process crashes (deploy, OOM, node failure) after page 4 of 10 has committed.

**Why it happens:** each page's `writeOutboxBatch` call is its own `@Transactional` unit — so pages 1 through 4 are durably queued — but `reindex()` itself tracks progress only in a local `queued` int and a `page` counter that live in that one request's stack frame. The summary `log.info` line that records how many documents were queued fires only *after* the `do...while` loop finishes normally. A crash mid-loop leaves no record anywhere — not in the logs, not in the response the caller never received — of how far the reindex actually got.

**Impact:** an operator running this specifically to *recover* from a corrupted index has no way to know whether the recovery itself completed, partially completed, or barely started, without independently querying Elasticsearch or Postgres to reconstruct progress. For a tool whose whole purpose is incident recovery, that's a meaningful gap in exactly the situation where clear signal matters most.

**Recommended fix:** log progress per page (not just a final summary), and/or return the last successfully-queued page/cursor to the caller so a retry can resume rather than restart the full window from `fromUpdatedAt`.

---

**Not found to be a problem, and worth stating explicitly rather than leaving unverified:** indexer-worker's own idempotency (upsert by document id) does correctly absorb both the at-least-once outbox delivery and Finding 1's duplicate-publish scenario — the review specifically checked whether duplicate delivery could cause a correctness bug downstream, and it doesn't. The findings above are about wasted work and observability, not data corruption.
