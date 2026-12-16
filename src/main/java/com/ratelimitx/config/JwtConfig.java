package com.ratelimitx.config;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;

@Configuration(proxyBeanMethods = false)
class JwtConfig {
    @Bean
    SecretKey signingKey(@Value("${auth.jwt.secret}") String encoded) {
        byte[] key;
        try {
            key = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("JWT secret must be standard Base64");
        }
        if (key.length < 32) {
            throw new IllegalArgumentException("JWT secret requires at least 32 random bytes");
        }
        return new SecretKeySpec(key, "HmacSHA256");
    }

    @Bean
    JwtEncoder encoder(SecretKey key) {
        return NimbusJwtEncoder.withSecretKey(key).algorithm(MacAlgorithm.HS256).build();
    }

    @Bean
    JwtDecoder decoder(SecretKey key, @Value("${auth.jwt.issuer}") String issuer) {
        var decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(Duration.ZERO), new JwtIssuerValidator(issuer), this::validateClaims));
        return decoder;
    }

    private OAuth2TokenValidatorResult validateClaims(Jwt jwt) {
        var now = Instant.now();
        var role = jwt.getClaims().get("role");
        if (jwt.getIssuedAt() != null && !jwt.getIssuedAt().isAfter(now)
                && jwt.getExpiresAt() != null && jwt.getExpiresAt().isAfter(now)
                && ("ADMIN".equals(role) || "USER".equals(role)) && validSubject(jwt.getSubject())) {
            return OAuth2TokenValidatorResult.success();
        }
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
    }

    private boolean validSubject(String subject) {
        try {
            return Long.parseLong(subject) > 0;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }
}
