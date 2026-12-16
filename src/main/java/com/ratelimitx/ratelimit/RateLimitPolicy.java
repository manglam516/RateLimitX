package com.ratelimitx.ratelimit;

public record RateLimitPolicy(long userId, long planId, int refillRate, int burstCapacity) {
    public static final int MAX_VALUE = 1_000_000;

    public RateLimitPolicy {
        if (userId <= 0 || planId <= 0 || refillRate < 1 || refillRate > MAX_VALUE
                || burstCapacity < 1 || burstCapacity > MAX_VALUE) {
            throw new IllegalArgumentException("Invalid user policy");
        }
    }
}
