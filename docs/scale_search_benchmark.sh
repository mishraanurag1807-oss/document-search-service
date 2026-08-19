#!/usr/bin/env bash
# Runs after docs/scale_bulk_load.py has populated the cluster. Load-tests
# GET /search through the REAL API (cache, bulkhead, tenant filter, the
# whole stack) against a tenant carrying its real share of a multi-million-
# document corpus -- not the ~300-document run in docs/benchmark.sh. This is
# the actual evidence behind any "works at 10M+ documents" claim.
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
TENANT="${TENANT:-scaletest-000}"
RESULTS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/scale_benchmark_results"
mkdir -p "$RESULTS_DIR"

command -v ab >/dev/null 2>&1 || { echo "ApacheBench (ab) not found on PATH" >&2; exit 1; }

echo "=== Corpus size ==="
TOTAL=$(curl -s "http://localhost:9200/documents/_count" | python3 -c "import json,sys; print(json.load(sys.stdin)['count'])")
TENANT_COUNT=$(curl -s "http://localhost:9200/documents/_count" -H "Content-Type: application/json" \
  -d "{\"query\":{\"term\":{\"tenantId\":\"$TENANT\"}}}" | python3 -c "import json,sys; print(json.load(sys.stdin)['count'])")
echo "Total documents in cluster: $TOTAL"
echo "Documents for tenant $TENANT: $TENANT_COUNT"
echo

run_ab() {
    local name="$1" path="$2" requests="$3" concurrency="$4"
    echo "=== $name (n=$requests, c=$concurrency) ==="
    ab -n "$requests" -c "$concurrency" -H "X-Tenant-Id: $TENANT" \
        "$BASE_URL$path" 2>&1 | tee "$RESULTS_DIR/$name.txt" \
        | grep -E "Requests per second|Complete requests|Non-2xx|  50%|  66%|  75%|  80%|  90%|  95%|  98%|  99%| 100%"
    echo
}

echo "=== Cold single-request latency (uncached, real volume) ==="
curl -s -o /dev/null -w "latency: %{time_total}s\n" "$BASE_URL/search?q=revenue" -H "X-Tenant-Id: $TENANT"
echo

run_ab "scale_keyword_warm"   "/search?q=revenue"                 500 20
run_ab "scale_semantic"       "/search?q=revenue&mode=semantic"   300 10
run_ab "scale_hybrid"         "/search?q=revenue&mode=hybrid"     300 10
run_ab "scale_faceted"        "/search?q=revenue&tag=finance"     300 20
run_ab "scale_acl_visibleTo"  "/search?q=revenue&visibleTo=user-1" 200 20

echo "Raw ab output saved under $RESULTS_DIR/"
