package com.ratelimitx.ratelimit;

public record RateLimitPolicy(long userId, long planId, int refillRate, int burstCapacity,
                              long assignmentRevision, long policyRevision) {
    public RateLimitPolicy(long userId, long planId, int refillRate, int burstCapacity) {
        this(userId, planId, refillRate, burstCapacity, 0, 0);
    }

    public static final int MAX_VALUE = 1_000_000;

    public RateLimitPolicy {
        if (assignmentRevision < 0 || policyRevision < 0 || userId <= 0 || planId <= 0 || refillRate < 1 || refillRate > MAX_VALUE
                || burstCapacity < 1 || burstCapacity > MAX_VALUE) {
            throw new IllegalArgumentException("Invalid user policy");
        }
    }
}
