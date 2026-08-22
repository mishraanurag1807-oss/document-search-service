# Adversarial Review

Act as an adversarial reviewer. Assume the implementation is wrong until proven otherwise by reading the actual code.

Try to break it through:

- concurrent requests, including multiple instances of the same service running the same scheduled job
- duplicate events (at-least-once delivery is the default assumption, not exactly-once)
- Kafka broker failures mid-publish
- Postgres failures mid-transaction
- Elasticsearch node failures mid-query or mid-index
- retries that arrive out of order or after a long delay
- partial transactions (crash between step N and step N+1 of a multi-step operation)
- replay/backfill running concurrently with live traffic
- a single high-volume tenant crowding out others sharing the same resource
- process restarts losing in-memory-only progress

Do not redesign the system. Focus on concrete failure modes in the current implementation, grounded in the actual code, not hypothetical architecture.

For every finding, provide:

- Failure scenario (specific inputs/timing, not "under load")
- Why it happens (the actual code path)
- Impact (data loss, duplication, delay, or nothing — say so if the impact is benign)
- Recommended fix
