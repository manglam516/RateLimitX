package com.ratelimitx;

import java.util.*;
import java.util.concurrent.*;
import com.ratelimitx.ratelimit.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import static org.assertj.core.api.Assertions.*;

class RedisRateLimiterTests extends IntegrationTest {
    @Autowired StringRedisTemplate template;
    @Autowired RateLimiter limiter;

    private String key(long id) {
        return "ratelimit:user:" + id;
    }

    private long timestamp(long id) {
        var h = template.opsForHash();
        return Long.parseLong((String) h.get(key(id), "last_refill_ms")) * 1000
                + Long.parseLong((String) h.get(key(id), "sub_ms"));
    }

    // Simulate a backward clock step so no real time elapses during contested requests.
    private void freeze(long id, String units) {
        long future = timestamp(id) / 1000 + 60_000;
        template.opsForHash().putAll(key(id), Map.of("tokens", units, "last_refill_ms", Long.toString(future)));
    }

    @Test
    void scriptCacheMissAndFractionalRefillUseServerTime() throws Exception {
        var p = new RateLimitPolicy(41, 1, 3, 1000);
        assertThat(limiter.acquire(p).remaining()).isEqualTo(999);
        assertThat(redis.execInContainer("redis-cli", "SCRIPT", "FLUSH").getExitCode()).isZero();
        template.opsForHash().put(key(41), "tokens", "1234567");
        long before = timestamp(41);
        var decision = limiter.acquire(p);
        long elapsed = timestamp(41) - before;
        long expected = 234567 + elapsed * 3;
        assertThat(elapsed).isPositive();
        assertThat(decision.remaining()).isEqualTo((int) (expected / 1_000_000));
        assertThat(template.opsForHash().get(key(41), "tokens")).isEqualTo(Long.toString(expected));
        assertThat(template.getExpire(key(41), TimeUnit.MILLISECONDS)).isBetween(330_000L, 333_335L);
    }

    @Test
    void twoLimitersShareOneAtomicBurstAndSafeExpiry() throws Exception {
        var p = new RateLimitPolicy(42, 1, 1, 10);
        var clients = List.of(limiter, new RedisRateLimiter(template));
        limiter.acquire(p);
        freeze(42, "10000000");
        long stamp = timestamp(42);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var start = new CountDownLatch(1);
            var calls = new ArrayList<Future<RateLimiter.Decision>>();
            for (int i = 0; i < 100; i++) {
                var client = clients.get(i % 2);
                calls.add(pool.submit(() -> {
                    start.await();
                    return client.acquire(p);
                }));
            }
            start.countDown();
            var counts = new ArrayList<Integer>();
            for (var call : calls) {
                var result = call.get(10, TimeUnit.SECONDS);
                if (result.allowed()) counts.add(result.remaining());
                else assertThat(result.retryAfterSeconds()).isGreaterThan(1);
            }
            assertThat(counts).containsExactlyInAnyOrder(0,1,2,3,4,5,6,7,8,9);
        }
        assertThat(timestamp(42)).isEqualTo(stamp);
        assertThat(template.getExpire(key(42), TimeUnit.SECONDS)).isGreaterThan(50);
        assertThat(limiter.acquire(new RateLimitPolicy(43, 1, 1, 10)).remaining()).isEqualTo(9);
    }

    @Test
    void policyFencesPreservePartialCreditAndRejectStaleBigints() {
        long version = 9007199254740992L;
        var initial = new RateLimitPolicy(44, 1, 1, 10, version, 0);
        limiter.acquire(initial);
        freeze(44, "1999999");
        var next = new RateLimitPolicy(44, 2, 10, 50, version + 1, 0);
        assertThat(limiter.acquire(next).remaining()).isZero();
        var edited = new RateLimitPolicy(44, 2, 20, 2, version + 1, 1);
        assertThat(limiter.acquire(edited).allowed()).isFalse();
        for (var stale : List.of(initial, next))
            assertThatThrownBy(() -> limiter.acquire(stale)).isInstanceOf(RateLimiter.Unavailable.class);
        assertThat(template.opsForHash().get(key(44), "tokens")).isEqualTo("999999");
        assertThat(template.opsForHash().get(key(44), "rate")).isEqualTo("20");
        freeze(44, "2000000");
        assertThat(limiter.acquire(new RateLimitPolicy(44, 2, 20, 1, version + 1, 2)).remaining()).isZero();
    }

    @Test
    void maximumPolicyAndLongIdleDoNotOverflow() {
        var p = new RateLimitPolicy(45, 1, 1000000, 1000000);
        limiter.acquire(p);
        template.opsForHash().putAll(key(45), Map.of("tokens", "0", "last_refill_ms", "0"));
        assertThat(limiter.acquire(p).remaining()).isEqualTo(999999);
        assertThat(template.opsForHash().get(key(45), "tokens")).isEqualTo("999999000000");
    }

    @Test
    void invalidStateAndDisconnectedRedisFailClosed() {
        var p = new RateLimitPolicy(46, 1, 1, 10);
        template.opsForValue().set(key(46), "wrong type");
        assertThatThrownBy(() -> limiter.acquire(p)).isInstanceOf(RateLimiter.Unavailable.class);
        var factory = new org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory("127.0.0.1", 1);
        try {
            factory.afterPropertiesSet();
            var disconnected = new RedisRateLimiter(new StringRedisTemplate(factory));
            assertThatThrownBy(() -> disconnected.acquire(p)).isInstanceOf(RateLimiter.Unavailable.class);
        } finally {
            factory.destroy();
        }
    }

    @Test
    void reassignmentCannotMaskIncompletePolicyState() {
        limiter.acquire(new RateLimitPolicy(47, 1, 1, 10));
        template.opsForHash().delete(key(47), "policy_revision");
        var newer = new RateLimitPolicy(47, 2, 10, 50, 1, 0);
        assertThatThrownBy(() -> limiter.acquire(newer)).isInstanceOf(RateLimiter.Unavailable.class);
        assertThat(template.opsForHash().get(key(47), "tokens")).isEqualTo("9000000");
        assertThat(template.opsForHash().get(key(47), "assignment_revision")).isEqualTo("0");
    }
}
