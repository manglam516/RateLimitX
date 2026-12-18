# Phase 8 — Request logging and analytics

Analytics describes recorded gateway traffic. Redis remains authoritative for admission. A lost event can affect a chart, never the next token decision. The APIs are implemented locally. Frontend work remains deferred.

## Capture boundary and privacy

[GatewayLogFilter](../src/main/java/com/ratelimitx/analytics/GatewayLogFilter.java) runs before Spring Security for /gateway and its children. The synchronous servlet chain returns through one finally block after MVC writes the response. OncePerRequestFilter skips error redispatch. The authentication filter attaches only matched route ID and identified user ID. The exchange marks the limiter decision and transport failures. No separate handler enqueues a second event.

```mermaid
flowchart TD
    Request --> Filter[Start monotonic timer]
    Filter --> Route{Route matched}
    Route -->|No| End[One completion event]
    Route -->|Yes| Key{Valid key}
    Key -->|No| End
    Key -->|Yes| Limit[Redis admission]
    Limit -->|Denied or unavailable| End
    Limit -->|Admitted| Proxy[Upstream exchange]
    Proxy --> End
    End --> Offer[Offer metadata without waiting for space]
```

The event contains nullable user and route IDs, an allowlisted HTTP method (unknown maps to OTHER), HTTP status, elapsed microseconds stored as numeric milliseconds, a fixed outcome and UTC completion instant. The generated ID belongs to PostgreSQL. No servlet objects, paths, IP addresses, query strings, credentials, headers, hashes or bodies cross the queue boundary. Management and health calls are excluded. A matched route can be known when the user is unknown. Requests rejected before reaching the servlet filter cannot be measured here.

Latency uses System.nanoTime differences, including upstream wait. It measures synchronous server processing through return of the filter chain. A committed response keeps its observed status on a later exception. An escaping uncommitted exception is treated as 500. These measurements cannot prove wire delivery, client latency or gateway-only overhead. Adding servlet asynchronous dispatch later would require a completion listener.

## Bounded producer and consumer

A producer submits work. A consumer processes it independently. Each JVM owns one ArrayBlockingQueue and one Spring-managed daemon worker in [RequestLogger](../src/main/java/com/ratelimitx/analytics/RequestLogger.java). A bounded queue caps memory during database stalls. The request thread uses offer, which returns false on saturation. It never waits for free capacity, a database connection or an insert. Brief synchronization inside a thread-safe queue is still possible.

```mermaid
flowchart LR
    Producers[Gateway threads] --> Offer{Space available}
    Offer -->|No| Drop[Count dropped event]
    Offer -->|Yes| Queue[Bounded FIFO per JVM]
    Queue --> Worker[One consumer]
    Worker --> Batch[Size or flush deadline]
    Batch --> DB[(PostgreSQL transaction)]
    DB -->|Failure| Loss[Count failed batch and lost events]
    DB -->|Commit| Read[SQL summaries and UTC buckets]
```

| Environment variable | Default | Accepted range and meaning |
| --- | ---: | --- |
| LOG_QUEUE_CAPACITY | 10000 | 1–1000000 waiting events |
| LOG_BATCH_SIZE | 200 | 1–10000, capped at queue capacity |
| LOG_FLUSH_MS | 500 | 1–60000 ms from first dequeued event in a batch |
| LOG_RETENTION_DAYS | 7 | 1–3650 elapsed periods of 24 hours |

Use the [existing environment setup](../README.md#local-development). Existing deployments can omit all four variables. For local experiments set LOG_BATCH_SIZE=2 and LOG_FLUSH_MS=100 before starting the JVM. Keep retention settings consistent across replicas. A shorter policy on one instance affects the shared database.

[LogStore](../src/main/java/com/ratelimitx/analytics/LogStore.java) binds a JDBC batch in one transaction. This amortizes commit costs without retaining JPA entities. A failed transaction discards the batch. There is no retry after an uncertain commit because duplicate rows would inflate counts. A synchronous insert would add database latency to every call. Unbounded asynchronous tasks could exhaust memory. A durable broker could improve replay but introduces additional infrastructure and deduplication work.

The consumer drains already queued work, then waits for remaining batch capacity until the deadline. On shutdown it stops accepting, attempts to drain and waits at most three seconds before interrupting the daemon and discarding queued work. A blocked driver may outlive the wait. In-flight commits can be ambiguous. A crash can lose queued events. The queue plus one batch bounds buffered records. The worker and scheduled cleanup share the application's database pool, so heavy analytics activity can still compete for resources.

**How can an immediate GET miss a completed request?** Eventual consistency means committed inserts become visible after the original response. The flush interval is a batching target. Backlog and database latency can add delay. Dropped records never catch up. Do not use these aggregates for billing or enforcement.

### Metrics and retention

Actuator's Micrometer registry contains the following per-process signals. Existing HTTP exposure restrictions remain unchanged. Collect through a trusted registry integration or inspect in tests.

| Meter | Interpretation |
| --- | --- |
| ratelimitx.logs.queued | Gauge of waiting events, excluding the current batch |
| ratelimitx.logs.dropped | Counter of known losses or abandoned events, including full queues and failed batches |
| ratelimitx.logs.failures | Failed operations, tagged operation=insert or operation=retention |

An insert failure can drop many events. A retention failure leaves old rows for a later run. Counters reset on restart. A process crash cannot record its own losses. No per-user or route labels are created.

[V7 migration](../src/main/resources/db/migration/V7__create_request_logs.sql) adds request_logs with foreign keys to users and routes, bounded outcomes, method and status checks, nonnegative NUMERIC(12,3) latency and TIMESTAMPTZ. A B-tree on created_at supports system scans and oldest-first deletion. The composite (user_id, created_at) supports equality then range for owner requests. Indexes cost extra writes. There is no route-specific aggregate yet.

```mermaid
flowchart TD
    A[Instance A] --> Pick[Select expired IDs by database time]
    B[Instance B] --> Pick
    Pick --> Locks[FOR UPDATE SKIP LOCKED]
    Locks --> Delete[Delete up to 10000 in one transaction]
    Delete --> Commit[Commit and release locks]
```

Cleanup starts after one minute and repeats one minute after completion. Each run processes up to twenty chunks. Replicas skip locked rows instead of waiting for or deleting the same work. The cutoff is strict and uses PostgreSQL now() minus the retention duration. Newer rows survive. Cleanup is periodic, so expiry is approximate and large backlogs may take multiple runs. This bounds individual transactions without a leader election service. Time partitioning would make large expirations cheaper at higher operational cost.

## Dashboard API

| GET path | Authorization and data |
| --- | --- |
| /api/v1/analytics/summary | Authenticated JWT, own identified requests |
| /api/v1/analytics/usage | Authenticated JWT, own time series |
| /api/v1/admin/analytics/summary | ADMIN JWT, all rows including anonymous failures |
| /api/v1/admin/analytics/usage | ADMIN JWT, system time series |

An administrator using the owner API still sees only their records. The JWT principal supplies the ID. A userId query parameter cannot change scope. API keys cannot authorize these endpoints. Missing authentication returns 401, insufficient role 403 and invalid time inputs 400.

Use ISO-8601 instants for optional from (inclusive) and to (exclusive). Defaults are the last 24 hours ending now. With only to supplied, from is 24 hours earlier. Maximum range is 31 days between 1970-01-01 and 2100-01-01 UTC. Usage accepts interval=hour (default) or day. PostgreSQL date_trunc with explicit UTC groups by absolute calendar boundaries, including partial first and last buckets. Results are chronological and sparse. Missing buckets can be displayed as zero observed records. No data returns zero summary metrics and an empty buckets array. A 31-day window can touch up to 745 hourly buckets. A range beyond retention cannot recover deleted rows.

```sh
BASE=http://127.0.0.1:8080/api/v1
TOKEN='<management-jwt>'
curl -fsS -H "Authorization: Bearer $TOKEN" "$BASE/analytics/summary"
curl -fsS -H "Authorization: Bearer $TOKEN" "$BASE/analytics/usage?interval=day&from=2026-12-17T00:00:00Z&to=2026-12-18T00:00:00Z"
```

Example summary and usage for a recorded 200, upstream 500 and gateway 429 in the same day.

```json
{"from":"2026-12-17T00:00:00Z","to":"2026-12-18T00:00:00Z","metrics":{"totalRequests":3,"admittedRequests":2,"rateLimitedRequests":1,"errorCount":1,"rejectionRate":0.3333333333333333,"averageLatencyMs":4.5}}
{"from":"2026-12-17T00:00:00Z","to":"2026-12-18T00:00:00Z","interval":"day","buckets":[{"bucketStart":"2026-12-17T00:00:00Z","metrics":{"totalRequests":3,"admittedRequests":2,"rateLimitedRequests":1,"errorCount":1,"rejectionRate":0.3333333333333333,"averageLatencyMs":4.5}}]}
```

[AnalyticsService](../src/main/java/com/ratelimitx/analytics/AnalyticsService.java) executes parameterized SQL aggregates. Each endpoint runs one query. Summary and usage can observe different commits. Use the same explicit bounds when comparing them.

| Metric | Formula |
| --- | --- |
| totalRequests | All recorded rows within scope and range |
| admittedRequests | SUCCESS (upstream status below 400), UPSTREAM_ERROR, CONNECTION_FAILURE and TIMEOUT |
| rateLimitedRequests | RATE_LIMITED only |
| errorCount | Status at least 400 excluding RATE_LIMITED. Includes upstream 429, AUTH_FAILURE, ROUTE_MISS, LIMITER_UNAVAILABLE, INVALID_REQUEST and GATEWAY_ERROR when applicable |
| rejectionRate | rateLimitedRequests / (admittedRequests + rateLimitedRequests), zero without decisions. Multiply by 100 for percent |
| averageLatencyMs | Sum of latency across all recorded rows divided by totalRequests, rounded to three decimals, zero for empty |

**Why can't we sum admitted, rejected and errors?** An admitted timeout spends a token and counts as an error. These groups overlap. A Redis failure has no reliable decision and stays out of the rejection denominator.

**Why not count every 429 as a rejection?** A backend can return its own 429 after admission. Stage markers preserve the source even when status codes coincide. Upstream 429 counts as admitted and erroneous.

**Why use SQL FILTER instead of several Java lists?** PostgreSQL evaluates conditional counts and average over the same filtered snapshot. Only aggregate rows cross JDBC. Precomputed daily totals could reduce repeated scans but would complicate late events and partial windows. Recompute rates from counts and weight latency by request count when combining buckets.

## Verification and failure exercises

- [LoggingFailureTests](../src/test/java/com/ratelimitx/LoggingFailureTests.java) takes an exclusive lock in a disposable PostgreSQL database. With capacity and batch size one, the first insert waited, the second event queued and the third was counted as dropped. Every unmatched request still returned 404. After release two rows appeared. A temporary constraint rejected the next insert. Failure and drop counters increased, and removing the constraint allowed the next event to persist. No body, header or query markers were found in stored rows.
- [AnalyticsTests](../src/test/java/com/ratelimitx/AnalyticsTests.java) checks UTC boundaries, averaging, an upstream 429, authorization and anonymous rows. [RedisGatewayTests](../src/test/java/com/ratelimitx/RedisGatewayTests.java) distinguishes a backend failure, actual quota rejection, corrupt limiter state, authentication failure and missing route. The 32-request reference-clock gateway test recorded exactly ten successful and 22 rate-limited events.
- Two independent Java 21 processes running the packaged application with shared disposable PostgreSQL and Redis served 40 requests across two keys and routes. After the writes drained, each process reported ten admissions, thirty gateway rejections and a 0.75 rejection rate for the owner. Both admin queries included two separate warm-up calls. Summary and usage agreed. These observations do not guarantee lossless logging at higher loads.

## Shutdown review

**What if a producer races shutdown?** Previously a producer could read the running flag, pause, then enqueue after the consumer exited. Volatile visibility alone cannot make two operations atomic. Closing admission now shares a short monitor with the running check and queue offer. The consumer never holds this monitor for database calls. Shutdown releases it before waiting for the worker. Producers may briefly contend for synchronization but never wait for free capacity or a database write.

After the three-second join budget, shutdown requests interruption and counts events actually removed from the queue. Counting a size snapshot before clearing could miscount work concurrently taken by the consumer. An in-flight transaction can still finish or fail. The wait budget applies to the worker join, not JVM termination or an uninterruptible driver. The shutdown regression test stalls the writer, queues work and verifies that both abandoned and late events are counted. A separate test supplies three-day retention and forces a cleanup exception to check the retention failure meter.
