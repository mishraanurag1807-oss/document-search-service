# Enterprise Experience Showcase

The assignment asks for real examples from your own experience, in 1-2 paragraphs each. These need to be true and specific enough to hold up under follow-up questions in the interview — I haven't filled these in because I don't have your actual project history. Below are the four prompts from the assignment with guidance on what makes a strong answer for each; replace each with your own material.

## 1. A similar distributed system you've built, and its scale/impact

*What to include*: what the system did, roughly how large (documents/requests/users/data volume), what architecture you chose and why, and what impact it had (e.g., "reduced search latency from X to Y," "supported N tenants," "handled Z requests/day").

*Draft here:*

> _[Your answer]_

## 2. A performance optimization that resulted in significant improvements

*What to include*: the specific bottleneck you found (ideally with a number — "p99 latency was 2.1s"), how you diagnosed it (profiling tool, query plan, load test), what you changed, and the measured result. Concrete before/after numbers are far more convincing than "we made it faster."

*Draft here:*

> _[Your answer]_

## 3. A critical production incident you resolved in a distributed system

*What to include*: what broke and how you found out (alert, customer report), your diagnosis process, the fix (both the immediate mitigation and any follow-up root-cause fix), and what changed afterward (a new alert, a runbook, a design change) so it wouldn't recur. Incident stories are usually the most interview-relevant of the four — interviewers probe on the diagnostic process specifically.

*Draft here:*

> _[Your answer]_

## 4. An architectural decision you made that balanced competing concerns

*What to include*: the trade-off (e.g., consistency vs. availability, latency vs. cost, simplicity vs. flexibility), the options you considered, why you chose what you did, and — ideally — how it held up later (did the trade-off prove correct, or did you have to revisit it?). This assignment's own write path (Postgres synchronous + Kafka async indexing, §5 of `ARCHITECTURE.md`) is an example of exactly this kind of trade-off, if you want a model for the shape of the answer.

*Draft here:*

> _[Your answer]_

---

*Tell me the raw facts for any of these — even rough bullet points — and I'll help tighten them into the expected format.*
