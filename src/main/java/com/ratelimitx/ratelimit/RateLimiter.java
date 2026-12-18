package com.ratelimitx.ratelimit;

public interface RateLimiter {
    Decision acquire(RateLimitPolicy policy);

    record Decision(boolean allowed, int remaining, long retryAfterSeconds) {}
}
