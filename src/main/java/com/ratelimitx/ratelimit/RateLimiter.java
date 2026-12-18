package com.ratelimitx.ratelimit;

public interface RateLimiter {
    Decision acquire(RateLimitPolicy policy);

    final class Unavailable extends RuntimeException {
        public Unavailable() {
            super("Admission unavailable");
        }
    }

    record Decision(boolean allowed, int remaining, long retryAfterSeconds) {}
}
