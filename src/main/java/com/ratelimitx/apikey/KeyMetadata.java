package com.ratelimitx.apikey;

import java.time.Instant;
import com.fasterxml.jackson.annotation.JsonProperty;

public record KeyMetadata(long id, String name, String keyPrefix, Instant createdAt, Instant revokedAt) {
    @JsonProperty
    public String status() {
        return revokedAt == null ? "ACTIVE" : "REVOKED";
    }
}
