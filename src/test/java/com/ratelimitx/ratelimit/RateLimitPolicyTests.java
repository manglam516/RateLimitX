package com.ratelimitx.ratelimit;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class RateLimitPolicyTests {
    @Test
    void rejectsInvalidIdentitiesAndUnsafeLimits() {
        assertThatIllegalArgumentException().isThrownBy(() -> new RateLimitPolicy(0, 1, 1, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> new RateLimitPolicy(1, -1, 1, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> new RateLimitPolicy(1, 1, 0, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> new RateLimitPolicy(1, 1, 1, 1_000_001));
    }
}
