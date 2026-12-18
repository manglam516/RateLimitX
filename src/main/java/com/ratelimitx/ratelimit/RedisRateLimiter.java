package com.ratelimitx.ratelimit;

import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

@Component
public final class RedisRateLimiter implements RateLimiter {
    private static final RedisScript<List> ACQUIRE =
            RedisScript.of(new ClassPathResource("redis/acquire.lua"), List.class);
    private final StringRedisTemplate redis;

    public RedisRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Decision acquire(RateLimitPolicy policy) {
        List<?> reply;
        try {
            reply = redis.execute(ACQUIRE, List.of("ratelimit:user:" + policy.userId()),
                    Integer.toString(policy.refillRate()), Integer.toString(policy.burstCapacity()),
                    Long.toString(policy.planId()), Long.toString(policy.assignmentRevision()),
                    Long.toString(policy.policyRevision()));
        } catch (RuntimeException failure) {
            // A timeout may follow a committed debit. Never retry or grant local credit.
            throw new Unavailable();
        }
        if (reply == null || reply.size() != 3 || !(reply.get(0) instanceof Long allowed)
                || !(reply.get(1) instanceof Long remaining) || !(reply.get(2) instanceof Long retry))
            throw new Unavailable();
        if (allowed == 1 && remaining >= 0 && remaining < policy.burstCapacity() && retry == 0)
            return new Decision(true, remaining.intValue(), 0);
        if (allowed == 0 && remaining == 0 && retry > 0)
            return new Decision(false, 0, retry);
        throw new Unavailable();
    }
}
