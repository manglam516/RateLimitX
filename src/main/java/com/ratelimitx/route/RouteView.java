package com.ratelimitx.route;

import java.time.Instant;

public record RouteView(long id, String name, String pathPrefix, String targetUrl, boolean enabled,
                        Instant createdAt, Instant updatedAt) {}
