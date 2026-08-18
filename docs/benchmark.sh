#!/usr/bin/env bash
# Load-tests GET /search against a seeded corpus using ApacheBench (ab),
# which ships with macOS/most Linux distros, so this runs with no extra
# tooling install. Uses the "benchmark" tenant (see
# db/migration/V2__seed_benchmark_tenant.sql), which has a high rate limit
# so the results measure search/indexing latency, not the rate limiter.
#
# These numbers come from one laptop running the whole stack (Postgres,
# Kafka, Elasticsearch, Qdrant, both app services) in Docker Compose
# alongside the benchmark client itself -- they are NOT representative of
# production hardware with dedicated, properly-sized nodes. They exist to
# show the prototype under measured load and to sanity-check the design
# (e.g. cache hit vs miss latency), not as an SLA claim. See
# docs/PRODUCTION_READINESS.md "Performance" for what a real load test
# against the 500ms p95 / 1000 req/s target would require.
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
TENANT="benchmark"
DOC_COUNT="${DOC_COUNT:-300}"
RESULTS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/benchmark_results"
mkdir -p "$RESULTS_DIR"

command -v ab >/dev/null 2>&1 || { echo "ApacheBench (ab) not found on PATH" >&2; exit 1; }

TOPICS=("revenue growth" "customer churn" "infrastructure outage" "security incident" \
        "product launch" "hiring plan" "supply chain" "marketing campaign" \
        "quarterly earnings" "database migration")

echo "=== Seeding $DOC_COUNT documents into tenant '$TENANT' ==="
seed_one() {
    local i="$1"
    local topic="${TOPICS[$((i % ${#TOPICS[@]}))]}"
    curl -s -o /dev/null -X POST "$BASE_URL/documents" \
        -H "X-Tenant-Id: $TENANT" -H "Content-Type: application/json" \
        -d "{\"title\":\"Report $i: $topic\",\"content\":\"Document $i discusses $topic in detail, including metrics, trends, and next steps for $topic initiatives.\",\"tags\":[\"bench\"]}"
}
export -f seed_one
export BASE_URL TENANT
TOPICS_JOINED=$(IFS='|'; echo "${TOPICS[*]}")
export TOPICS_JOINED
seq 1 "$DOC_COUNT" | xargs -P 20 -I {} bash -c 'IFS="|" read -ra TOPICS <<< "$TOPICS_JOINED"; seed_one {}'

echo "=== Waiting for indexing to settle ==="
for i in $(seq 1 30); do
    TOTAL=$(curl -s "$BASE_URL/search?q=report&size=1" -H "X-Tenant-Id: $TENANT" | python3 -c "import json,sys; print(json.load(sys.stdin)['total'])")
    echo "indexed so far: $TOTAL / $DOC_COUNT"
    [ "$TOTAL" -ge "$DOC_COUNT" ] && break
    sleep 1
done

run_ab() {
    local name="$1" path="$2" requests="$3" concurrency="$4"
    echo
    echo "=== $name (n=$requests, c=$concurrency) ==="
    ab -n "$requests" -c "$concurrency" -H "X-Tenant-Id: $TENANT" \
        "$BASE_URL$path" 2>&1 | tee "$RESULTS_DIR/$name.txt" \
        | grep -E "Requests per second|Time per request|Percentage of the requests|  50%|  66%|  75%|  80%|  90%|  95%|  98%|  99%| 100%|Failed requests"
}

echo
echo "=== Cold single-request latency (uncached, first hit for this query) ==="
curl -s -o /dev/null -w "latency: %{time_total}s\n" "$BASE_URL/search?q=revenue%20growth" -H "X-Tenant-Id: $TENANT"

run_ab "keyword_search_warm_cache" "/search?q=revenue%20growth" 500 20
run_ab "semantic_search" "/search?q=revenue%20growth&mode=semantic" 300 10
run_ab "hybrid_search" "/search?q=revenue%20growth&mode=hybrid" 300 10
run_ab "faceted_search" "/search?q=report&tag=bench" 300 20

echo
echo "=== Cleaning up: deleting benchmark documents ==="
IDS=$(curl -s "$BASE_URL/search?q=report&size=$DOC_COUNT" -H "X-Tenant-Id: $TENANT" | python3 -c "import json,sys; print(' '.join(r['id'] for r in json.load(sys.stdin)['results']))")
for id in $IDS; do
    curl -s -o /dev/null -X DELETE "$BASE_URL/documents/$id" -H "X-Tenant-Id: $TENANT"
done
echo "done. Raw ab output saved under $RESULTS_DIR/"
