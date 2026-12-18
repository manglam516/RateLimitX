package com.ratelimitx.route;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "routes")
class Route {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    String name;
    String pathPrefix;
    String targetUrl;
    boolean enabled = true;
    Instant createdAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    Instant updatedAt = createdAt;

    RouteView view() {
        return new RouteView(id, name, pathPrefix, targetUrl, enabled, createdAt, updatedAt);
    }
}
