# ShopTriva — Redis Performance Benchmark

## Objective

Evaluate the effectiveness of Redis caching for frequently accessed catalog APIs under controlled load.

## Technology Stack

- Java 21
- Spring Boot 4.1
- MySQL 8
- Redis 7.4
- Lettuce
- Grafana k6
- Docker

## Caching Architecture

- Cache-aside pattern
- Typed JSON serialization
- Configurable TTL policies
- LRU memory eviction
- Post-commit cache invalidation
- Graceful database fallback during Redis outages
- Synchronous cache writes
- Automatic cache repopulation following expiration

## Benchmark Configuration

- Endpoint: GET /api/products/1
- Executor: constant-arrival-rate
- Duration: 60 seconds per measured run
- Load levels: 500 and 1,000 requests/sec
- Preallocated VUs: 300
- Maximum VUs: 500
- Request timeout: 5 seconds
- Hibernate SQL logging: Disabled
- Environment: Local development using Docker Desktop

## Results

| Load | Metric | MySQL Only | Redis Enabled | Reduction |
|---|---|---|---|---|
| 500 RPS | Average | 3.37 ms | 1.54 ms | 54.30% |
| 500 RPS | P95 | 4.74 ms | 1.83 ms | 61.39% |
| 500 RPS | P99 | 18.40 ms | 8.54 ms | 53.59% |
| 1000 RPS | Average | 2.95 ms | 1.73 ms | 41.36% |
| 1000 RPS | P95 | 4.24 ms | 2.13 ms | 49.76% |
| 1000 RPS | P99 | 11.83 ms | 11.90 ms | -0.59% |

## Reliability

- Successful requests across four measured runs: 180,002
- HTTP failures: 0
- Dropped iterations: 0
- Response validation success: 100%

## Automated Testing

128 automated tests passing, including 13 dedicated Redis integration tests covering:

- Cache population and retrieval
- Database query avoidance
- JSON serialization
- TTL expiration
- Post-commit invalidation
- Transaction rollback
- Redis outage handling
- Infrastructure recovery

## Limitations

These results represent local single-product hot-key read benchmarks. They do not establish production capacity, mixed-workload performance or maximum sustainable throughput.

The reported results are individual measured runs rather than medians across repeated experiments. Cache invalidation is eventually consistent, with TTL bounding stale entries under ordinary cache eviction failures.

## Conclusion

Redis caching improved average latency by up to 54.30% and P95 latency by up to 61.39% in the tested workloads. The Redis-enabled endpoint sustained 1,000 requests/sec with average latency of 1.73 ms and zero HTTP failures.
