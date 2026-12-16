package com.ratelimitx.apikey;

import com.ratelimitx.ratelimit.RateLimitPolicy;

public record ApiKeyIdentity(long apiKeyId, RateLimitPolicy policy) {}
