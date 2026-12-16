package com.ratelimitx;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import com.ratelimitx.auth.AdminBootstrap;
import com.ratelimitx.user.UserService;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.*;

class AuthTests extends IntegrationTest {
    private static final String REGISTER = "/api/v1/auth/register";
    private static final String LOGIN = "/api/v1/auth/login";
    private static final String ME = "/api/v1/users/me";
    private static final String ADMIN = "/api/v1/admin/users";

    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder passwords;
    @Autowired UserService users;
    @Autowired Validator validator;
    @Autowired JwtDecoder decoder;
    @Autowired SecretKey signingKey;

    private final String email = UUID.randomUUID() + "@example.org";
    private final String password = UUID.randomUUID().toString();

    private Map<String, String> registration(String address, String secret) {
        return Map.of("name", "Ada", "email", address, "password", secret);
    }

    private JsonNode request(String path, Object body, String token, int expected) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(20)).header("Accept", "application/json");
        if (body != null) {
            builder.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        }
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(path).isEqualTo(expected);
            assertThat(response.headers().firstValue("Set-Cookie")).isEmpty();
            assertThat(response.body().contains("passwordHash") || response.body().contains("$2a$")
                    || response.body().contains(password)).isFalse();
            JsonNode result = json.readTree(response.body());
            if (expected == 401) {
                assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
            }
            if (expected >= 400) {
                assertThat(response.headers().firstValue("Content-Type").orElse(""))
                        .startsWith("application/problem+json");
                assertThat(result.path("status").asInt()).isEqualTo(expected);
                assertThat(result.has("trace")).isFalse();
            }
            return result;
        }
    }

    private String login() throws Exception {
        var result = request(LOGIN, Map.of("email", " " + email.toUpperCase(java.util.Locale.ROOT) + " ",
                "password", password), null, 200);
        assertThat(result.path("tokenType").asString()).isEqualTo("Bearer");
        assertThat(result.path("expiresIn").asInt()).isEqualTo(1800);
        return result.path("accessToken").asString();
    }

    @Test
    void registrationAndLoginUseNormalizedIdentityAndSafeDtos() throws Exception {
        var account = request(REGISTER, registration(" " + email.toUpperCase(java.util.Locale.ROOT), password), null, 201);
        assertThat(account.path("email").asString()).isEqualTo(email);
        assertThat(account.path("role").asString()).isEqualTo("USER");
        assertThat(account.path("plan").asString()).isEqualTo("FREE");
        assertThat(account.has("createdAt")).isTrue();
        String hash = jdbc.queryForObject("SELECT password_hash FROM users WHERE email=?", String.class, email);
        assertThat(hash.startsWith("$2") && passwords.matches(password, hash)).isTrue();
        String token = login();
        Jwt jwt = decoder.decode(token);
        assertThat(jwt.getSubject()).isEqualTo(account.get("id").asString());
        assertThat(jwt.getClaims().keySet()).containsExactlyInAnyOrder("sub", "role", "iat", "exp", "iss");
        assertThat(jwt.getHeaders().get("alg")).isEqualTo("HS256");
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(30));
        assertThat(request(ME + "?id=999", null, token, 200)).isEqualTo(account);
        request(ADMIN, null, token, 403);
        request("/actuator/info", null, token, 403);
    }

    @Test
    void minimumPasswordLengthIsAcceptedAndRejectedValuesStayPrivate() throws Exception {
        String minimum = password.substring(0, 8);
        request(REGISTER, registration(email, minimum), null, 201);
        var failure = request(LOGIN, Map.of("email", email, "password", minimum + "x"), null, 401);
        assertThat(failure.toString().contains(minimum)).isFalse();
    }

    @Test
    void duplicateEmailsConflictEvenAfterNormalization() throws Exception {
        request(REGISTER, registration(email, password), null, 201);
        request(REGISTER, registration(email, password), null, 409);
        request(REGISTER, registration(" " + email.toUpperCase(java.util.Locale.ROOT) + " ", password), null, 409);
    }

    @Test
    void onlyOneConcurrentInsertSucceeds() throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + REGISTER))
                    .timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(registration(email, password))))
                    .build();
            java.util.concurrent.Callable<Integer> submit = () -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            };
            var first = pool.submit(submit);
            var second = pool.submit(submit);
            assertThat(java.util.List.of(first.get(), second.get())).containsExactlyInAnyOrder(201, 409);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE email=?", Integer.class, email)).isOne();
    }

    @Test
    void invalidFieldsAndEscalationAreRejected() throws Exception {
        request(REGISTER, Map.of(), null, 400);
        request(REGISTER, Map.of("name", "Ada\u0000", "email", email, "password", password), null, 400);
        request(REGISTER, registration("bad-email", password), null, 400);
        request(REGISTER, registration(email, "x".repeat(7)), null, 400);
        request(REGISTER, registration(email, "é".repeat(37)), null, 400);
        request(REGISTER, Map.of("name", " ", "email", email, "password", password), null, 400);
        for (String key : new String[]{"id", "plan", "planId", "role"}) {
            var payload = new java.util.HashMap<>(registration(email, password));
            payload.put(key, "ADMIN");
            request(REGISTER, payload, null, 400);
        }
        request(REGISTER, registration(email, "é".repeat(36)), null, 201);
        request(LOGIN, Map.of("email", email, "password", "é".repeat(36) + "x"), null, 401);
    }

    @Test
    void failedLoginsDoNotDistinguishMissingUsers() throws Exception {
        var invalid = Map.of("email", email, "password", password + "wrong");
        var missing = request(LOGIN, invalid, null, 401);
        request(REGISTER, registration(email, password), null, 201);
        assertThat(request(LOGIN, invalid, null, 401)).isEqualTo(missing);
    }

    @Test
    void bootstrapIsIdempotentAndAdminCanPageUsers() throws Exception {
        bootstrap(password).afterSingletonsInstantiated();
        bootstrap(password + "changed").afterSingletonsInstantiated();
        String token = login();
        var me = request(ME, null, token, 200);
        assertThat(me.path("role").asString()).isEqualTo("ADMIN");
        assertThat(me.path("plan").asString()).isEqualTo("FREE");
        assertThat(request(ADMIN, null, token, 200).get("size").asInt()).isEqualTo(20);
        request(ADMIN + "?size=100", null, token, 200);
        request(ADMIN + "?size=0", null, token, 400);
        var page = request(ADMIN + "?size=1", null, token, 200);
        assertThat(page.path("users").size()).isOne();
        assertThat(page.path("users").get(0).has("plan")).isTrue();
        request(ADMIN + "?size=101", null, token, 400);
        request(ADMIN + "?page=-1", null, token, 400);
        request(ADMIN + "?page=bad", null, token, 400);
        request("/api/v1/plans", null, token, 200);
        request("/api/v1/admin/routes", null, token, 403);
    }

    private AdminBootstrap bootstrap(String secret) {
        return new AdminBootstrap(users, validator, "Admin", email, secret);
    }

    @Test
    void bootstrapRefusesInvalidConfigurationAndNeverElevatesUsers() throws Exception {
        assertThatThrownBy(() -> bootstrap("")).isInstanceOf(IllegalArgumentException.class);
        request(REGISTER, registration(email, password), null, 201);
        assertThatThrownBy(() -> bootstrap(password).afterSingletonsInstantiated()).isInstanceOf(IllegalStateException.class);
        request(ADMIN, null, login(), 403);
    }

    @Test
    void rejectsMissingMalformedExpiredForgedOrWrongIssuerTokens() throws Exception {
        request(ME, null, null, 401);
        request(ME, null, "not.a.token", 401);
        String good = signed(signingKey, "test-issuer", 300, MacAlgorithm.HS256);
        request(ADMIN, null, good, 200);
        request(ADMIN, null, good.substring(0, good.lastIndexOf('.') + 1) + "invalid", 401);
        request(ADMIN, null, signed(signingKey, "test-issuer", -30, MacAlgorithm.HS256), 401);
        request(ADMIN, null, signed(signingKey, "other", 300, MacAlgorithm.HS256), 401);
        byte[] random = new byte[64];
        new java.security.SecureRandom().nextBytes(random);
        request(ADMIN, null, signed(new SecretKeySpec(random, "HmacSHA256"), "test-issuer", 300, MacAlgorithm.HS256), 401);
        request(ADMIN, null, signed(new SecretKeySpec(signingKey.getEncoded(), "HmacSHA512"), "test-issuer", 300, MacAlgorithm.HS512), 401);
    }

    private String signed(SecretKey key, String issuer, int seconds, MacAlgorithm algorithm) {
        var encoder = NimbusJwtEncoder.withSecretKey(key).algorithm(algorithm).build();
        var claims = JwtClaimsSet.builder().subject("1").issuer(issuer).claim("role", "ADMIN")
                .issuedAt(Instant.now().minusSeconds(60)).expiresAt(Instant.now().plusSeconds(seconds)).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(algorithm).build(), claims)).getTokenValue();
    }
}
