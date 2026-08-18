-- A tenant provisioned with a high per-second limit, standing in for a
-- customer whose contract calls for higher throughput. Used by
-- docs/benchmark.sh so the rate limiter (a real, load-bearing feature)
-- doesn't dominate the load-test numbers -- the point of the benchmark is
-- search/indexing latency under concurrency, not re-proving the rate
-- limiter (which already has its own unit tests and is exercised in
-- docs/curl_examples.sh).
INSERT INTO tenants (tenant_id, name, rate_limit_per_second) VALUES
    ('benchmark', 'Benchmark Tenant', 100000);
