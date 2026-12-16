package com.ratelimitx.apikey;

import java.time.Instant;

import com.ratelimitx.user.UserAccount;
import jakarta.persistence.*;

@Entity
@Table(name = "api_keys")
class ApiKey {
    @Id
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    private UserAccount owner;
    private String name;
    private String keyHash;
    private String keyPrefix;
    private Instant createdAt;
    private Instant revokedAt;

    protected ApiKey() {}
}
