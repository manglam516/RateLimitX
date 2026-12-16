package com.ratelimitx.apikey;

import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ApiKeyAuthenticationService {
    private final ApiKeyRepository keys;

    ApiKeyAuthenticationService(ApiKeyRepository keys) {
        this.keys = keys;
    }

    // For the future gateway filter. Never expose this lookup as an HTTP endpoint.
    @Transactional(readOnly = true)
    public ApiKeyIdentity authenticate(String rawKey) {
        if (!ApiKeyGenerator.validFormat(rawKey)) {
            throw invalidKey();
        }
        return keys.resolveActiveKey(ApiKeyGenerator.digest(rawKey)).orElseThrow(this::invalidKey);
    }

    private BadCredentialsException invalidKey() {
        return new BadCredentialsException("Invalid API key");
    }
}
