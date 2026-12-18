package com.ratelimitx;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

import com.ratelimitx.apikey.ApiKeyAuthenticationService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.*;

abstract class ManagementTest extends IntegrationTest {
    protected static final String KEYS = "/api/v1/keys";
    protected static final String PLANS = "/api/v1/plans";
    protected static final String POLICY = "/api/v1/admin/plans/";
    protected static final String ADMIN_EMAIL = "operator@example.org";
    protected static final String PASSWORD = UUID.randomUUID().toString();

    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired ApiKeyAuthenticationService authentication;
    protected final HttpClient client = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void bootstrap(DynamicPropertyRegistry properties) {
        properties.add("auth.bootstrap.enabled", () -> true);
        properties.add("auth.bootstrap.email", () -> ADMIN_EMAIL);
        properties.add("auth.bootstrap.name", () -> "Operator");
        properties.add("auth.bootstrap.password", () -> PASSWORD);
    }

    @AfterEach
    void closeClient() {
        client.close();
    }

    protected JsonNode call(String method, String path, String token, Object body, int expected) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Accept", "application/json").timeout(Duration.ofSeconds(15));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        var payload = body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
        var response = client.send(builder.method(method, payload).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(method + " " + path).isEqualTo(expected);
        if (expected == 204) {
            assertThat(response.body()).isEmpty();
            return null;
        }
        assertThat(response.body().matches("(?s).*[a-fA-F0-9]{64}.*")).isFalse();
        assertThat(response.body().contains("keyHash") || response.body().contains("key_hash")
                || response.body().contains("passwordHash")).isFalse();
        if (expected == 201 && path.equals(KEYS)) {
            assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        } else {
            assertThat(response.body().matches("(?s).*rlx_[A-Za-z0-9_-]{43}.*")).isFalse();
        }
        var value = json.readTree(response.body());
        if (expected >= 400) {
            assertThat(response.headers().firstValue("Content-Type").orElse(""))
                    .startsWith("application/problem+json");
            assertThat(value.get("status").asInt()).isEqualTo(expected);
        }
        return value;
    }

    protected String login(String email) throws Exception {
        return call("POST", "/api/v1/auth/login", null, Map.of("email", email, "password", PASSWORD), 200)
                .get("accessToken").asString();
    }

    protected String user() throws Exception {
        String email = UUID.randomUUID() + "@example.org";
        call("POST", "/api/v1/auth/register", null,
                Map.of("email", email, "name", "Client", "password", PASSWORD), 201);
        return login(email);
    }

    protected JsonNode create(String token) throws Exception {
        return call("POST", KEYS, token, Map.of("name", "  Build agent  "), 201);
    }

    protected long planId(String name) {
        return jdbc.queryForObject("SELECT id FROM plans WHERE name=?", Long.class, name);
    }

    protected String raw(JsonNode created) {
        return created.get("apiKey").asString();
    }

}
