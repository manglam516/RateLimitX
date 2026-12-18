package com.ratelimitx.ratelimit;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.springframework.scheduling.annotation.Scheduled;

public final class InMemoryTokenBucket implements RateLimiter {
    private static final long TOKEN = 1_000_000_000L;
    private final ConcurrentHashMap<Long, Bucket> buckets = new ConcurrentHashMap<>();
    private final LongSupplier clock;

    public InMemoryTokenBucket(LongSupplier clock) {
        this.clock = clock;
    }

    private record Bucket(long balance, long timestamp, long capacity, int rate, Decision decision) {
        boolean recovered(long elapsed) {
            // Compare first. Multiplying an arbitrary idle interval by the rate can overflow.
            return elapsed >= Math.ceilDiv(capacity - balance, rate);
        }
    }

    @Override
    public Decision acquire(RateLimitPolicy policy) {
        return buckets.compute(policy.userId(), (id, previous) -> {
            long now = clock.getAsLong();
            long capacity = TOKEN * policy.burstCapacity();
            long available = capacity;
            if (previous != null) {
                long elapsed = Math.max(0L, now - previous.timestamp);
                now = previous.timestamp + elapsed;
                if (!previous.recovered(elapsed)) {
                    available = Math.min(capacity, previous.balance + elapsed * previous.rate);
                }
            }
            boolean allowed = available >= TOKEN;
            long balance = allowed ? available - TOKEN : available;
            long retry = allowed ? 0 : Math.ceilDiv(TOKEN - balance, TOKEN * policy.refillRate());
            var decision = new Decision(allowed, (int) (balance / TOKEN), retry);
            return new Bucket(balance, now, capacity, policy.refillRate(), decision);
        }).decision;
    }

    @Scheduled(fixedDelay = 60_000)
    void reclaimFullBuckets() {
        for (Long id : buckets.keySet()) {
            buckets.computeIfPresent(id, (key, current) ->
                    current.recovered(clock.getAsLong() - current.timestamp) ? null : current);
        }
    }

    int bucketCount() {
        return buckets.size();
    }
}
