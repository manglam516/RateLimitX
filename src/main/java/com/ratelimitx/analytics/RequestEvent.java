package com.ratelimitx.analytics;

import java.time.Instant;

record RequestEvent(Long userId, Long routeId, String method, int status, long micros, String outcome,
                    Instant createdAt) {}
