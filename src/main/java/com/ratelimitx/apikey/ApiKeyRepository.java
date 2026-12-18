package com.ratelimitx.apikey;

import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface ApiKeyRepository extends Repository<ApiKey, Long> {
    @Modifying
    @Query(value = """
            INSERT INTO api_keys(user_id, name, key_hash, key_prefix)
            VALUES (:ownerId, :name, :hash, :prefix)
            ON CONFLICT (key_hash) DO NOTHING
            """, nativeQuery = true)
    int insert(long ownerId, String name, String hash, String prefix);

    Optional<KeyMetadata> findByOwnerIdAndKeyHash(long ownerId, String keyHash);

    Optional<KeyMetadata> findByOwnerIdAndId(long ownerId, long id);

    Page<KeyMetadata> findByOwnerId(long ownerId, Pageable pageable);

    @Modifying
    @Query(value = """
            UPDATE api_keys SET revoked_at = greatest(clock_timestamp(), created_at)
            WHERE user_id = :ownerId AND id = :id AND revoked_at IS NULL
            """, nativeQuery = true)
    int revoke(long ownerId, long id);

    boolean existsByOwnerIdAndId(long ownerId, long id);

    @Query("""
            select new com.ratelimitx.apikey.ApiKeyIdentity(k.id,
                new com.ratelimitx.ratelimit.RateLimitPolicy(u.id, p.id, p.refillRate, p.burstCapacity,
                        u.assignmentRevision, p.policyRevision))
            from ApiKey k join k.owner u join u.plan p
            where k.keyHash = :hash and k.revokedAt is null
            """)
    Optional<ApiKeyIdentity> resolveActiveKey(String hash);
}
