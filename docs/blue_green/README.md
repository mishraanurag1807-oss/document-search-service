# Blue-Green Deployment Demo

This demonstrates the cutover mechanism, not a claim that docker-compose is a
production deployment target (it isn't — see `docs/PRODUCTION_READINESS.md`
Operations section). The same idea (two full versions running side by side,
an L7 proxy in front, health-gate before cutover, instant rollback) is what a
real blue-green setup on Kubernetes/ECS/a real load balancer does; here nginx
plays that role.

## What's running

- `search-api` ("blue") — the existing service, unchanged, `APP_VERSION=blue`.
- `search-api-green` ("green") — a second instance of the same image,
  `APP_VERSION=green`, reachable directly on host port 8082 for direct
  health/debug checks.
- `nginx` — reverse proxy on host port 8090, the single address clients
  should use during the demo. It starts routed to blue.

Both instances share the same Postgres/Kafka/Elasticsearch/Redis/Qdrant —
this demo is about the app-tier cutover mechanism, not data migration.

## Walkthrough

```bash
# 1. Bring up the main stack, then layer the blue-green overlay on top
docker compose up -d
docker compose -f docker-compose.yml -f docker-compose.bluegreen.yml up -d --build

# 2. Confirm nginx is serving blue
curl -s http://localhost:8090/version   # {"version":"blue"}

# 3. In one terminal, watch traffic continuously through the cutover
while true; do curl -s -o /dev/null -w "%{http_code} " http://localhost:8090/health; sleep 0.2; done

# 4. In another terminal, cut over to green (health-gates green first,
#    then reloads nginx — no dropped connections, watch step 3's terminal)
bash docs/blue_green/switch.sh green
curl -s http://localhost:8090/version   # {"version":"green"}

# 5. Roll back just as easily
bash docs/blue_green/switch.sh blue
```

`switch.sh` refuses to cut over if the target isn't reporting healthy on
`/health` first — the same health-gate a real deployment pipeline would use
before shifting traffic.

## Why this shape

- **Zero-downtime cutover**: `nginx -s reload` finishes in-flight requests on
  the old upstream and routes new ones to the new upstream — there's no
  window where nginx has no valid backend.
- **Instant rollback**: the non-active color keeps running the whole time;
  rollback is the same one-line command in the other direction, not a
  redeploy.
- **Cutover is independent of code changes**: green here runs the identical
  image as blue (just a different `APP_VERSION` env var) so the demo isolates
  the deployment mechanism from "did the new code work" — in a real rollout
  green would be built from a new commit/tag.

## Teardown

```bash
docker compose -f docker-compose.yml -f docker-compose.bluegreen.yml down
```
