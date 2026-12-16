package com.ratelimitx.auth;

import java.time.Duration;
import java.time.Instant;

import com.ratelimitx.user.Registration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Service;

@Service
public class TokenService {
    private final AuthenticationManager authentication;
    private final JwtEncoder encoder;
    private final String issuer;
    private final Duration lifetime;

    public TokenService(AuthenticationManager authentication, JwtEncoder encoder,
                        @Value("${auth.jwt.issuer}") String issuer,
                        @Value("${auth.jwt.lifetime}") Duration lifetime) {
        if (issuer.isBlank() || !issuer.equals(issuer.strip()) || lifetime.getNano() != 0
                || lifetime.toSeconds() < 1
                || lifetime.compareTo(Duration.ofDays(1)) > 0) {
            throw new IllegalArgumentException("Check JWT issuer and lifetime (whole seconds, 1 second to 24 hours)");
        }
        this.authentication = authentication;
        this.encoder = encoder;
        this.issuer = issuer;
        this.lifetime = lifetime;
    }

    record AccessToken(String accessToken, String tokenType, long expiresIn) {
        @Override
        public String toString() {
            return "AccessToken[redacted]";
        }
    }

    AccessToken login(String email, String password) {
        if (!Registration.fitsBcrypt(password)) {
            throw new BadCredentialsException("Invalid credentials");
        }
        var credentials = UsernamePasswordAuthenticationToken.unauthenticated(email, password);
        return issue(authentication.authenticate(credentials));
    }

    private AccessToken issue(Authentication principal) {
        var now = Instant.now();
        var role = principal.getAuthorities().iterator().next().getAuthority().substring("ROLE_".length());
        var claims = JwtClaimsSet.builder().issuer(issuer).subject(principal.getName())
                .issuedAt(now).expiresAt(now.plus(lifetime)).claim("role", role).build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        var token = encoder.encode(JwtEncoderParameters.from(header, claims));
        return new AccessToken(token.getTokenValue(), "Bearer", lifetime.toSeconds());
    }
}
