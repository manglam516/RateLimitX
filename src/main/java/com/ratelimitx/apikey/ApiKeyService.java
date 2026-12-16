package com.ratelimitx.apikey;

import java.time.Instant;
import java.util.List;

import com.ratelimitx.common.Pagination;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
class ApiKeyService {
    private final ApiKeyRepository keys;
    private final ApiKeyGenerator generator;

    ApiKeyService(ApiKeyRepository keys, ApiKeyGenerator generator) {
        this.keys = keys;
        this.generator = generator;
    }

    record CreatedKey(long id, String name, String keyPrefix, Instant createdAt, String apiKey) {
        @Override
        public String toString() {
            return "CreatedKey[redacted]";
        }
    }

    record KeyPage(List<KeyMetadata> keys, int page, int size, long totalElements) {}

    @Transactional
    public CreatedKey create(long ownerId, String name) {
        for (int attempt = 0; attempt < 3; attempt++) {
            String raw = generator.generate();
            String hash = ApiKeyGenerator.digest(raw);
            String prefix = ApiKeyGenerator.displayPrefix(raw);
            // ON CONFLICT returns zero without marking this transaction rollback-only.
            if (keys.insert(ownerId, name, hash, prefix) == 1) {
                var saved = keys.findByOwnerIdAndKeyHash(ownerId, hash).orElseThrow();
                return new CreatedKey(saved.id(), saved.name(), prefix, saved.createdAt(), raw);
            }
        }
        throw new IllegalStateException("Could not allocate API key");
    }

    public KeyPage list(long ownerId, int page, int size) {
        var result = keys.findByOwnerId(ownerId, Pagination.byId(page, size));
        return new KeyPage(result.getContent(), page, size, result.getTotalElements());
    }

    public KeyMetadata get(long ownerId, long id) {
        return keys.findByOwnerIdAndId(ownerId, id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional
    public void revoke(long ownerId, long id) {
        if (keys.revoke(ownerId, id) == 0 && !keys.existsByOwnerIdAndId(ownerId, id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }
}
