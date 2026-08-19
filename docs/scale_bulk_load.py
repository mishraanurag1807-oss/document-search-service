#!/usr/bin/env python3
"""
Bulk-loads synthetic documents directly into Elasticsearch via _bulk,
matching the exact field structure indexer-worker's ElasticsearchIndexService
produces (tenantId, title, content, tags, permissions (nested),
viewerPrincipalIds, embedding). Deliberately bypasses the real write
pipeline (POST /documents -> outbox -> Kafka -> indexer-worker) -- that path
is already verified correct at small scale in curl_examples.sh; the point of
this script is to put meaningful *volume* behind the search layer so its
latency/capacity claims are evidence-based, not to re-prove indexing
correctness.

Usage: python3 scale_bulk_load.py <target_doc_count> <num_tenants> [es_url]
"""
import json
import random
import sys
import time
import urllib.request
import uuid

TOPICS = [
    ("revenue growth", "Revenue grew this quarter driven by strong enterprise renewals and new customer acquisition."),
    ("customer churn", "Churn increased slightly among smaller accounts while enterprise retention stayed strong."),
    ("infrastructure outage", "A brief infrastructure outage affected a subset of requests during the maintenance window."),
    ("security incident", "The security team investigated an incident and confirmed no customer data was affected."),
    ("product launch", "The product launch introduced several new features requested by enterprise customers."),
    ("hiring plan", "The hiring plan for next quarter focuses on engineering and customer success roles."),
    ("supply chain", "Supply chain delays impacted delivery timelines for hardware-dependent deployments."),
    ("marketing campaign", "The marketing campaign drove a measurable increase in inbound demo requests."),
    ("quarterly earnings", "Quarterly earnings exceeded analyst expectations on the back of margin improvement."),
    ("database migration", "The database migration completed with minimal downtime and no data loss."),
]
FILLER = ["team", "quarter", "customer", "platform", "region", "initiative", "roadmap",
          "deployment", "release", "review", "budget", "vendor", "partner", "metric"]
ROLES = ["viewer", "editor", "owner"]


def random_vector(dim=32):
    v = [random.gauss(0, 1) for _ in range(dim)]
    norm = sum(x * x for x in v) ** 0.5
    return [x / norm for x in v] if norm > 0 else v


def make_doc(tenant_id, doc_num):
    topic_title, topic_body = random.choice(TOPICS)
    filler_words = " ".join(random.choices(FILLER, k=random.randint(3, 8)))
    principal_count = random.choice([0, 0, 1, 2])
    permissions = [{"principalId": f"user-{random.randint(1, 500)}", "role": random.choice(ROLES)}
                   for _ in range(principal_count)]
    viewer_ids = list({p["principalId"] for p in permissions})
    return {
        "tenantId": tenant_id,
        "title": f"Doc {doc_num}: {topic_title.title()}",
        "content": f"{topic_body} {filler_words}.",
        "tags": random.sample(["finance", "engineering", "quarterly", "internal", "flagship", "ops"], k=random.randint(1, 3)),
        "permissions": permissions,
        "viewerPrincipalIds": viewer_ids,
        "embedding": random_vector(),
    }


def bulk_index(es_url, index, docs):
    lines = []
    for doc_id, doc in docs:
        lines.append(json.dumps({"index": {"_index": index, "_id": doc_id}}))
        lines.append(json.dumps(doc))
    body = ("\n".join(lines) + "\n").encode("utf-8")
    req = urllib.request.Request(
        f"{es_url}/_bulk", data=body,
        headers={"Content-Type": "application/x-ndjson"}, method="POST")
    with urllib.request.urlopen(req, timeout=60) as resp:
        result = json.loads(resp.read())
    if result.get("errors"):
        sample = next((i for i in result["items"] if i["index"].get("error")), None)
        raise RuntimeError(f"bulk index reported errors, sample: {sample}")


def main():
    target = int(sys.argv[1])
    num_tenants = int(sys.argv[2])
    es_url = sys.argv[3] if len(sys.argv) > 3 else "http://localhost:9200"
    index = "documents"
    batch_size = 2000

    tenants = [f"scaletest-{i:03d}" for i in range(num_tenants)]
    indexed = 0
    start = time.time()
    last_report = start

    while indexed < target:
        n = min(batch_size, target - indexed)
        docs = []
        for _ in range(n):
            tenant_id = tenants[indexed % num_tenants]
            docs.append((str(uuid.uuid4()), make_doc(tenant_id, indexed)))
            indexed += 1
        bulk_index(es_url, index, docs)

        now = time.time()
        if now - last_report >= 5:
            elapsed = now - start
            rate = indexed / elapsed if elapsed > 0 else 0
            print(f"indexed {indexed}/{target} ({rate:.0f} docs/sec, {elapsed:.0f}s elapsed)", flush=True)
            last_report = now

    elapsed = time.time() - start
    print(f"DONE: indexed {indexed} documents across {num_tenants} tenants in {elapsed:.1f}s "
          f"({indexed / elapsed:.0f} docs/sec)", flush=True)


if __name__ == "__main__":
    main()
