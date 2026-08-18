#!/usr/bin/env bash
# Sample requests for every endpoint. Run `docker compose up -d` first and
# wait ~30s for all services to report healthy (check with `GET /health`).
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"

echo "=== Health check ==="
curl -s "$BASE_URL/health" | python3 -m json.tool

echo
echo "=== Create a document (tenant: acme) ==="
CREATE_RESPONSE=$(curl -s -X POST "$BASE_URL/documents" \
  -H "X-Tenant-Id: acme" \
  -H "Content-Type: application/json" \
  -d '{
    "title": "Q3 Financial Report",
    "content": "Revenue grew 12 percent year over year, driven by strong enterprise renewals.",
    "tags": ["finance", "quarterly"]
  }')
echo "$CREATE_RESPONSE"
DOC_ID=$(echo "$CREATE_RESPONSE" | python3 -c "import json,sys; print(json.load(sys.stdin)['id'])")
echo "Created document: $DOC_ID"

echo
echo "=== Poll until indexed (async pipeline via Kafka -> indexer-worker) ==="
for i in $(seq 1 10); do
  STATUS=$(curl -s "$BASE_URL/documents/$DOC_ID" -H "X-Tenant-Id: acme" | python3 -c "import json,sys; print(json.load(sys.stdin)['status'])")
  echo "status=$STATUS"
  [ "$STATUS" = "INDEXED" ] && break
  sleep 1
done
# status=INDEXED means indexer-worker's ES write was *accepted*, not that it's
# necessarily searchable yet -- Elasticsearch's default 1s refresh interval
# means a just-accepted write can miss the very next query. See
# docs/ARCHITECTURE.md Sec.5 "Consistency model".
sleep 1.5

echo
echo "=== Get document by id ==="
curl -s "$BASE_URL/documents/$DOC_ID" -H "X-Tenant-Id: acme" | python3 -m json.tool

echo
echo "=== Keyword search (BM25 + fuzzy + highlighting) ==="
curl -s "$BASE_URL/search?q=revenue" -H "X-Tenant-Id: acme" | python3 -m json.tool

echo
echo "=== Semantic search (Qdrant; see docs/ARCHITECTURE.md for the mock-embedding caveat) ==="
curl -s "$BASE_URL/search?q=revenue&mode=semantic" -H "X-Tenant-Id: acme" | python3 -m json.tool

echo
echo "=== Hybrid search (reciprocal rank fusion of keyword + semantic) ==="
curl -s "$BASE_URL/search?q=revenue&mode=hybrid" -H "X-Tenant-Id: acme" | python3 -m json.tool

echo
echo "=== Faceted search: facet counts on tags, then drill into one ==="
curl -s "$BASE_URL/search?q=revenue" -H "X-Tenant-Id: acme" | python3 -m json.tool
curl -s "$BASE_URL/search?q=revenue&tag=finance" -H "X-Tenant-Id: acme" | python3 -m json.tool

echo
echo "=== Tenant isolation: a different tenant cannot see this document ==="
curl -s -w "\nstatus: %{http_code}\n" "$BASE_URL/documents/$DOC_ID" -H "X-Tenant-Id: globex"

echo
echo "=== Delete the document ==="
curl -s -w "\nstatus: %{http_code}\n" -X DELETE "$BASE_URL/documents/$DOC_ID" -H "X-Tenant-Id: acme"

echo
echo "=== Confirm it's gone ==="
curl -s -w "\nstatus: %{http_code}\n" "$BASE_URL/documents/$DOC_ID" -H "X-Tenant-Id: acme"

echo
echo "=== Error cases ==="
echo "-- missing X-Tenant-Id header --"
curl -s -w "\nstatus: %{http_code}\n" "$BASE_URL/documents/$DOC_ID"

echo "-- unknown tenant --"
curl -s -w "\nstatus: %{http_code}\n" -X POST "$BASE_URL/documents" \
  -H "X-Tenant-Id: ghost-corp" -H "Content-Type: application/json" -d '{"title":"x","content":"y"}'

echo "-- validation failure (blank title) --"
curl -s -w "\nstatus: %{http_code}\n" -X POST "$BASE_URL/documents" \
  -H "X-Tenant-Id: acme" -H "Content-Type: application/json" -d '{"title":"","content":"y"}'

echo
echo "=== Rate limiting: burst 40 concurrent requests against a 20/s limit ==="
seq 1 40 | xargs -P 40 -I {} curl -s -o /dev/null -w "%{http_code}\n" "$BASE_URL/search?q=test" -H "X-Tenant-Id: acme" | sort | uniq -c
