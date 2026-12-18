# Phase 7 — One quota across gateway processes

Redis is the runtime [RateLimiter](../src/main/java/com/ratelimitx/ratelimit/RateLimiter.java). PostgreSQL still owns identities and policies. The [Phase 6 arithmetic](TOKEN_BUCKET.md) remains the reference for a single process. Its local implementation has no runtime bean or fallback path. A JVM lock cannot coordinate a second gateway. Two independent full FREE buckets could admit 20 simultaneous requests instead of 10.

```mermaid
flowchart LR
    A[Key A1] --> G1[Gateway JVM 1]
    B[Key A2] --> G2[Gateway JVM 2]
    G1 --> PG[(PostgreSQL policy and revisions)]
    G2 --> PG
    G1 --> R[(Shared Redis user 42)]
    G2 --> R
    R --> D{Decision}
    D -->|Admit| U[Forward once]
    D -->|Exhausted| Q[429 and Retry-After]
    D -->|Uncertain| F[503 without quota headers]
```

## Hash and arithmetic

A Redis Hash is one key containing named values. Both credentials for user 42 address `ratelimit:user:42`. One expiry covers the entire record. A serialized JSON string would need decoding for every change. Separate keys would complicate synchronized expiry. The state contains no credential or digest.

| Fields | Meaning |
| --- | --- |
| tokens | Remaining integer microtokens. 250000 means a quarter token. |
| last_refill_ms, sub_ms | Redis time high-water mark in milliseconds plus a 0–999 microsecond remainder |
| capacity, rate | Last observed whole-token capacity and tokens per second |
| plan, assignment_revision, policy_revision | Exact decimal plan ID and two database revision counters |

[acquire.lua](../src/main/resources/redis/acquire.lua) runs a bounded sequence with one key and no scans. Redis executes the script without interleaving another client. This closes the read-modify-write race where two clients both see one remaining token. Pipelining only reduces round trips. WATCH with optimistic retries adds contention. Lua blocks other Redis commands during execution, so keep the work constant. Atomic execution does not roll back a write on a subsequent script error. Validate before mutation and treat a missing reply as uncertain.

```text
now = TIME.seconds * 1000000 + TIME.microseconds
stamp = max(now, previousStamp)
elapsed = stamp - previousStamp
fullAfter = ceil((oldCapacity * 1000000 - balance) / oldRate)
if missing or elapsed >= fullAfter: available = newCapacity * 1000000
otherwise: available = min(newCapacity * 1000000, balance + elapsed * oldRate)
if available >= 1000000: debit exactly 1000000
otherwise: retain available and reject
remaining = floor(balanceAfterDecision / 1000000)
retrySeconds = ceil((stamp - now + ceil((1000000 - available) / newRate)) / 1000000)
```

Retry applies only to denials. At 3 tokens/s, 333333 microseconds earn 999999 units. One more microsecond earns three units and leaves two after admission. Denials retain credit. A backward clock step freezes new credit until time catches up and adds that gap to Retry-After. A forward jump can accelerate refill. Redis TIME aligns processes but is still wall time.

**Why change the reference unit?** Redis TIME has microsecond resolution. Lua numbers use binary64, with consecutive integers exact through 2^53. Epoch nanoseconds exceed that bound. Current epoch microseconds and the supported timestamp range (through 8 trillion milliseconds) fit. The policy ceiling of one million gives at most 10^12 balance units. Compare time to the ceiling of missing credit divided by rate before multiplying. Thus even years of inactivity cannot produce an oversized product. Rounding near the integer boundary is safe within these bounds because the minimum nonzero fractional distance is 1/divisor and the dividend is far below 2^53. Explicit decimal formatting preserves stored integers. BIGINT identifiers and revisions can exceed 2^53 and remain strings.

## Policy changes and expiry

[Flyway V6](../src/main/resources/db/migration/V6__policy_revisions.sql) initializes two JPA version fields at zero. The existing active-key join returns both in the same snapshot. A user assignment change advances the user revision. Editing a shared plan advances its plan revision without rewriting all users. Writers must participate in versioning. Direct SQL edits that bypass these counters are unsupported.

```mermaid
flowchart TD
    Read[Read hash and Redis TIME] --> Missing{Missing}
    Missing -->|Yes| Full[Start at current capacity]
    Missing -->|No| Compare{Snapshot acceptable}
    Compare -->|No| Stop[503 without mutation]
    Compare -->|Yes| Refill[Refill at previous rate]
    Refill -->|Fully recovered| Full
    Refill -->|Partial| Clamp[Clamp to new capacity]
    Clamp --> Decide[Admit or deny]
    Full --> Decide
    Decide --> Save[HSET then PEXPIREAT]
```

Compare unsigned decimal revisions by length and then lexical order. Assignment takes priority. For the same assignment require the same plan, reject older plan versions and reject conflicting limits at equal versions. For example, reassignment from FREE revision 8 to PRO revision 2 is valid if assignment revision increases. A delayed FREE request then gets 503 without reverting the bucket. Rejecting stale work trades availability for consistent headers and admission. An upgrade with 0.4 tokens retains 0.4 until more time accrues. As in Phase 6, natural full recovery makes the next request equivalent to initialization.

The fence covers the lifetime of a hash. There is no distributed transaction between PostgreSQL and Redis. A snapshot acquired before a commit can run before Redis sees a newer version. Expiry or state loss removes revision history too. Long-delayed requests should not be treated as a durable policy audit trail.

**Why not expire after a fixed idle minute?** A capacity of 200 at 1/s needs 200 seconds from empty. Premature expiry would grant a fresh burst. Every decision sets absolute expiry in milliseconds to `floor(stamp/1000) + 1 + ceil(capacity * 1000 / rate)`. The guard covers the sub-millisecond remainder. Anchoring to the retained high-water mark also covers clock rollback. Active users keep refreshing expiry. A full horizon costs more memory than a deficit-only lifetime but safely bounds inactive retention under a progressing clock.

## Script execution and failure handling

[RedisRateLimiter](../src/main/java/com/ratelimitx/ratelimit/RedisRateLimiter.java) shares one classpath RedisScript and uses StringRedisTemplate. Spring Data Redis requests EVALSHA by script digest. On NOSCRIPT the server has not executed it, so Spring can safely use EVAL with the body. Script cache loss is independent of bucket loss. A timeout is different. Redis may already have consumed the token. The client never deliberately retries an uncertain decision. Lettuce rejects disconnected commands and its replay filter excludes queued commands on reconnect. Connection recovery still permits new requests.

| Condition | Gateway behavior |
| --- | --- |
| Admission | Forward once. Report capacity, whole remaining credit and refill rate, including on upstream errors. No refund. |
| Insufficient balance | 429 with the same three headers and rounded-up Retry-After. No upstream attempt. |
| Connection failure, timeout, script error, stale snapshot or invalid reply | Generic 503 with no quota or retry headers. No forwarding or local fallback. |
| Missing or invalid key | Existing authentication runs first. No token debit. |

**Why fail closed?** Local fallback during an outage would multiply available quota by the number of replicas. The cost is lost availability and possibly a charged request that never reached the upstream. No exact-once delivery guarantee spans Redis and HTTP. Management operations remain PostgreSQL-backed. Actuator may report DOWN during Redis failure.

Use the existing [startup instructions](../README.md#local-development). All gateways must use the same PostgreSQL, Redis database, compatible policy bounds and approved origins. Optional REDIS_CONNECT_TIMEOUT and REDIS_COMMAND_TIMEOUT both default to 2s. Keep both positive and finite. These bound individual waits, not total request time. Inspect a disposable test user's state without printing credentials.

```sh
docker compose exec -T redis redis-cli HGETALL ratelimit:user:42
docker compose exec -T redis redis-cli PTTL ratelimit:user:42
./mvnw -Dtest=RedisRateLimiterTests,RedisGatewayTests test
```

Redis noeviction prevents silent pressure-based eviction. Exhausted memory can reject writes and cause 503. Compose uses a named volume and AOF with every-second synchronization. Restart can lose recent debits. A lost or expired key starts full, and restored stale state may change the balance. One Redis server is a single point of failure. Persistence provides neither high availability nor strict quota preservation after data loss.

## Local evidence and interview drills

- Java 21 clean verify passed 63 tests. The frozen-clock Phase 6 gateway suite explicitly injects the reference limiter. RedisRateLimiterTests and RedisGatewayTests use real isolated Redis with the runtime limiter. The tests cover script cache flush, precise credit, rollback, expiration, maximum rates, concurrent acquisition, revisions beyond 2^53, plan reassignment, failures and HTTP responses.
- Two independent packaged JVMs on separate loopback ports shared disposable PostgreSQL and Redis. Create a FREE user with two keys and the [Products route](GATEWAY.md#api-examples). Warm each JVM with another user's key. Alternate the two user keys and ports across 40 concurrent GETs. Bracket traffic with Redis TIME and verify the interval is below one second at 1 token/s. The measured interval was 151164 microseconds. JVM 1 admitted 4 and rejected 16. JVM 2 admitted 6 and rejected 14. Successful remaining counts covered 9 through 0 once each. Distribution across processes is scheduling-dependent. This is a correctness observation, not a throughput benchmark.
- Pausing only the disposable Redis returned 503 without quota headers through both processes. Authenticated key listing remained available. The container was resumed and disposable infrastructure and JVMs cleaned up. Do not pause shared development services.
- **Would synchronized Java protect this test?** Each process has its own locks. Only the shared atomic state transition serializes both processes.
- **Why retain PostgreSQL reads?** API key revocation and current plan resolution already happen there. Redis holds consumption state. Caching policy separately would introduce another invalidation problem.
- **What did the rollback fixture prove?** A deliberately future-dated hash retained its timestamp, delayed retry and stayed alive through the catch-up interval. Blindly replacing that timestamp with a smaller value could count elapsed time twice.

## Final verification

Review found that a newer assignment could skip validation of a missing old plan revision because the comparison short-circuited. Lua now checks all stored IDs and revisions before comparing, and requires unsigned decimal state. A regression test removes the plan revision and attempts reassignment. The operation fails closed without modifying credit or assignment. Java 21 clean verify passed 64 tests with no skips, errors or failures.

Two packaged JVMs shared one disposable PostgreSQL and Redis pair. Two routes and two keys competed for a single FREE budget. Redis TIME bracketed 40 requests in 139415 microseconds, shorter than one whole token refill. Both processes admitted five and rejected fifteen. An independent loopback upstream counted exactly ten calls. Pausing Redis produced header-free quota failures (503 without quota headers) in 2.018 and 2.046 seconds, with no additional upstream traffic. Management remained available. After resume both JVMs forwarded successfully without restart. Redis counted four EVALSHA calls across two timeouts and two recovery requests. No extra replay was observed.

**Does a 503 guarantee no debit?** No. Commands may execute after the caller times out. Only the absence of upstream forwarding is guaranteed for that failed admission. Pause preserves memory. Restarting with lost AOF writes can lose credit history and policy fences. This exercise establishes neither high availability nor a production latency bound.
