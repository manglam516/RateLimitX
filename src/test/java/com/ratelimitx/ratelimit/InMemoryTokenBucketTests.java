package com.ratelimitx.ratelimit;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class InMemoryTokenBucketTests {
    private final AtomicLong time = new AtomicLong();
    private final InMemoryTokenBucket engine = new InMemoryTokenBucket(time::get);
    private final RateLimitPolicy policy = new RateLimitPolicy(1, 1, 3, 2);

    @Test
    void exactFractionalBoundarySurvivesDenialsAndDebits() {
        assertThat(engine.acquire(policy).remaining()).isOne();
        assertThat(engine.acquire(policy).remaining()).isZero();
        time.set(333_333_333);
        assertThat(engine.acquire(policy)).isEqualTo(new RateLimiter.Decision(false, 0, 1));
        time.incrementAndGet();
        assertThat(engine.acquire(policy).allowed()).isTrue();
        time.set(666_666_667);
        assertThat(engine.acquire(policy).allowed()).isTrue();
        assertThat(engine.acquire(policy).allowed()).isFalse();
    }

    @Test
    void capsLongIdlePeriodBeforeMultiplicationAndDiscardsExcess() {
        var fast = new RateLimitPolicy(1, 1, 1_000_000, 2);
        engine.acquire(fast);
        time.set(Long.MAX_VALUE);
        assertThat(engine.acquire(fast).remaining()).isOne();
        assertThat(engine.acquire(fast).remaining()).isZero();
        assertThat(engine.acquire(fast).allowed()).isFalse();
    }

    @Test
    void changingPlanCarriesFractionAndClampsDowngrades() {
        var pro = new RateLimitPolicy(1, 2, 10, 50);
        engine.acquire(policy);
        engine.acquire(policy);
        time.set(100_000_000);
        assertThat(engine.acquire(pro).allowed()).isFalse();
        time.addAndGet(70_000_000);
        assertThat(engine.acquire(pro).remaining()).isZero();
        time.addAndGet(500_000_000);
        assertThat(engine.acquire(policy).remaining()).isOne();
        assertThat(engine.acquire(pro).remaining()).isZero();
    }

    @Test
    void cleanupRequiresFullRecoveryAndMatchesRetainedState() {
        var retained = new InMemoryTokenBucket(time::get);
        retained.acquire(policy);
        engine.acquire(policy);
        time.set(333_333_333);
        engine.reclaimFullBuckets();
        assertThat(engine.bucketCount()).isOne();
        time.incrementAndGet();
        engine.reclaimFullBuckets();
        assertThat(engine.bucketCount()).isZero();
        var upgrade = new RateLimitPolicy(1, 2, 10, 50);
        assertThat(engine.acquire(upgrade)).isEqualTo(retained.acquire(upgrade));
    }

    @Test
    void concurrentCleanupAndAdmissionsCannotOverspend() throws Exception {
        var start = new CountDownLatch(1);
        var admitted = new AtomicInteger();
        engine.acquire(policy);
        time.set(1_000_000_000);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new java.util.ArrayList<Future<?>>();
            for (int i = 0; i < 200; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    engine.reclaimFullBuckets();
                    if (engine.acquire(policy).allowed()) admitted.incrementAndGet();
                    return null;
                }));
            }
            start.countDown();
            for (var result : futures) result.get(10, TimeUnit.SECONDS);
        }
        assertThat(admitted.get()).isEqualTo(2);
        assertThat(engine.acquire(new RateLimitPolicy(2, 1, 3, 2)).remaining()).isOne();
    }
}
