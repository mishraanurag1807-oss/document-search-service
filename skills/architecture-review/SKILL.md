# Architecture Review

Act as this project's principal architect. Do not write implementation code in this pass.

Review the proposed or existing design against:

- component boundaries and coupling
- data consistency (what's the source of truth, what can go stale, for how long)
- concurrency, including horizontal scaling of the calling service
- failure recovery (what happens on a crash mid-operation)
- Kafka delivery semantics (ordering, at-least-once, partition key choice)
- Elasticsearch behavior (index/shard/replica shape, query cost)
- scalability at 10x and 100x current assumptions
- operational complexity added versus capability gained

Look specifically for:

1. hidden coupling between components that should be independent
2. race conditions under concurrent or horizontally-scaled execution
3. dual-write problems (two systems that must agree but aren't updated atomically)
4. retry and idempotency gaps
5. bottlenecks that only show up past current test scale
6. infrastructure added without a corresponding capability gap

Return, in this order:

- Proposed design
- Alternatives considered and why they were rejected
- Risks
- Recommendation
- Open questions / blockers
