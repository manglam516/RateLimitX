# Phase 6 — Local Token Bucket

This guide records the Phase 6 reference implementation. See [Phase 7](DISTRIBUTED_LIMITING.md) for the current Redis runtime.

One running Java process enforces a burst and a sustained rate for each authenticated user. Restarting loses balances. Two instances have independent budgets. Phase 7 replaces this runtime. Performance benchmarks remain future work.

## Where admission happens

```mermaid
flowchart TD
    Request --> Route[Match enabled route] --> Key[Authenticate API key]
    Key --> Policy[Resolve current user and plan]
    Policy --> Validate[Check method body and destination]
    Validate --> Decide[Atomic acquire by user ID]
    Decide -->|Insufficient| Reject[429 with Retry-After]
    Decide -->|Debit one| Proxy[Gateway MVC exchange]
    Proxy --> Response[Forward status or return transport failure]
    Management[JWT management request] --> Controllers[Management controllers]
```

[GatewayConfiguration](../src/main/java/com/ratelimitx/gateway/GatewayConfiguration.java) calls `limiter.acquire(context.identity().policy())` after the existing validation checks. Keys A1 and A2 for the same user compete across Product and Order. A different user on FREE has an independent balance. Upstream 500, connection refusal and timeout all cost one admission. Refunding would allow unlimited retries during outages. Invalid credentials, missing routes, local validation failures and management operations consume nothing.

## Arithmetic and worked example

A Token Bucket stores permission to send up to C requests immediately. It earns r tokens per second even between closely spaced requests. With balance B and elapsed seconds t under unchanged policy,

```text
available = min(C, B + t × r)
allowed = available >= 1
balance = available - (allowed ? 1 : 0)
remaining = floor(balance)
retry seconds on denial = ceil((1 - balance) / r)
```

New users start full. With FREE (C=10, r=1), ten simultaneous admissions leave zero. A call 250 ms later sees 0.25, returns 429 and retains 0.25. Another 750 ms earns 0.75, allowing exactly one request. The next immediate call is denied. Retry-After is a whole-second estimate, never a reservation. With current integer rates of at least one, the positive delay rounds up to one second.

| Response header | First FREE admission | FREE denial |
| --- | --- | --- |
| X-RateLimit-Limit | 10 | 10 |
| X-RateLimit-Remaining | 9 | 0 |
| X-RateLimit-Refill-Rate | 1 | 1 |
| Retry-After | absent unless supplied by upstream | 1 |

After [creating a route](GATEWAY.md#api-examples), use a privately supplied key in a trusted shell with tracing disabled.

```sh
curl -i -H "X-API-Key: $KEY" http://127.0.0.1:8080/gateway/products/123
```

A locally rejected call returns application/problem+json with status 429. Concurrent responses can arrive out of decision order. For deterministic examples use `./mvnw -Dtest=InMemoryTokenBucketTests,GatewayTests test` with Java 21 and Docker.

## State and concurrency

[InMemoryTokenBucket](../src/main/java/com/ratelimitx/ratelimit/InMemoryTokenBucket.java) stores integer billionths of a token. Elapsed nanoseconds multiplied by tokens per second give exactly these units. At rate 3, 333,333,333 ns earns 999,999,999 units. One additional nanosecond crosses the threshold. Whole-token truncation at each request would lose progress. Floating point can drift near the threshold.

Use an injected LongSupplier backed by System.nanoTime. Only differences matter. Wall-clock adjustments cannot create extra credit. Sample inside ConcurrentHashMap.compute so waiting callers use serialized time. Clamp negative elapsed time to zero without rewinding the timestamp. With the existing maximum capacity of one million, balances fit in 10^15 units. Compare elapsed against ceil(missing units / rate) before multiplication to avoid overflow on long idle intervals.

```mermaid
flowchart LR
    Operation --> Lock[Atomic map operation for user]
    Lock --> Check{Missing or fully recovered}
    Check -->|Yes| Full[Use full current capacity]
    Check -->|No| Carry[Earn at previous rate and clamp]
    Full --> Debit[Decide and publish immutable snapshot]
    Carry --> Debit
    Sweep[Scheduled sweep] --> Recheck[Atomic computeIfPresent]
    Recheck -->|Fully recovered| Remove[Remove]
    Recheck -->|Still depleted| Keep[Keep unchanged]
```

**Policy changes.** The previous observed rate applies through the next decision. If still depleted, preserve absolute fractional credit up to the new capacity. Apply the new rate thereafter, including after denial. Upgrading a balance of 0.4 from FREE to PRO leaves 0.4 and needs another 60 ms. Downgrading 37 to capacity 10 leaves 9 after admission. Once the old bucket naturally fills, the next decision starts at current capacity whether or not cleanup ran. An upgrade at that boundary can use the full new burst. Changes take effect in acquisition order using authenticated snapshots. There is no reconstruction of database edit times or ordering of in-flight policy snapshots.

**Cleanup.** Spring scans entries 60 seconds after the previous sweep finishes. Only fully recoverable entries can disappear. An idle bucket eventually recovers because all rates are positive. This bounds retention by refill time plus sweep delay under normal scheduling. The scan costs O(resident users) and does not cap peak active users. A hard size limit or arbitrary idle TTL could erase debt. A separate read followed by removal could erase a concurrent debit. Rechecking under the same per-key atomic map operation avoids that race. No refill thread writes balances.

## Interview review

- **Why a bucket instead of a fixed minute counter?** FREE can burst ten then sustain one per second without synchronized window resets. Sliding logs give stricter rolling counts at a higher memory cost. A leaky queue smooths output but adds waiting instead of immediate rejection.
- **Why is a concurrent map alone insufficient?** Separate reads and writes can admit two callers for one token. Compute serializes the transition and returns that caller's immutable decision. Neither SQL nor HTTP runs inside it. A global lock would serialize unrelated users.
- **Why replace the whole operation in Phase 7?** [RateLimiter](../src/main/java/com/ratelimitx/ratelimit/RateLimiter.java) exposes one decision. Separate remote load and save operations would race across replicas. The future Redis implementation will need shared server time and atomic Lua evaluation at `ratelimit:user:{userId}`. Local nanoTime values cannot be exchanged between JVMs.
- **How do we test without sleeps?** Advance a fake monotonic clock, submit competing requests at the same instant and count admissions. The HTTP test also checks the upstream hit counter, failure charges, management isolation and headers through real Spring Security and PostgreSQL.

## Verification

The Java 21 suite used a frozen clock for a 32-request HTTP burst across two routes and two keys for the same FREE user. Exactly ten calls reached the upstreams. Each successful remaining count from nine to zero appeared once. The other 22 calls received 429, zero remaining and Retry-After 1. The separate 200-task unit race interleaved cleanup with admission. These are correctness checks, not throughput measurements.

A packaged application with disposable PostgreSQL and Redis used the real monotonic clock and both Compose services. A temporary capacity of two made the sequence easy to reproduce. A Product 500 consumed the first token, Order consumed the second, and the next request was rejected. Management still worked. After 1.05 seconds another key for the same user could pass. Redis supplied infrastructure health only. Restarting the JVM discards in-memory quota state. Phase 7 now supplies shared enforcement.
