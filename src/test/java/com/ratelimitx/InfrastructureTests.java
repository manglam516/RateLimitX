package com.ratelimitx;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.endpoint.web.WebEndpointsSupplier;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.contributor.Status;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

class InfrastructureTests extends IntegrationTest {
    @Test
    void contextStartsWithWorkingPostgres(@Autowired JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("SELECT 1", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class))
                .isEqualTo(postgres.getDatabaseName());
    }

    @Test
    void flywayAppliedAndValidatedSchema(@Autowired Flyway flyway, @Autowired JdbcTemplate jdbc) {
        flyway.validate();
        assertThat(flyway.info().pending()).isEmpty();
        assertThat(jdbc.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank", String.class))
                .containsExactly("1", "2", "3", "4", "5", "6", "7");
    }

    @Test
    void migrationsSeedOnlyTheThreePlansAndBootstrapIsOff(@Autowired JdbcTemplate jdbc) {
        assertThat(jdbc.queryForList("""
                SELECT concat(name, '/', refill_rate, '/', burst_capacity) FROM plans
                """, String.class)).containsExactlyInAnyOrder("FREE/1/10", "PRO/10/50", "ENTERPRISE/100/200");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users", Long.class)).isZero();
    }

    @Test
    void redisRoundTrip(@Autowired StringRedisTemplate template) {
        String key = "verification:" + UUID.randomUUID();
        try {
            template.opsForValue().set(key, "ok", Duration.ofMinutes(1));
            assertThat(template.opsForValue().get(key)).isEqualTo("ok");
        } finally {
            template.delete(key);
        }
        assertThat(template.hasKey(key)).isFalse();
    }

    @Test
    void onlyHealthAndInfoAreExposed(@Autowired WebEndpointsSupplier endpoints) {
        assertThat(endpoints.getEndpoints())
                .extracting(endpoint -> endpoint.getEndpointId().toString())
                .containsExactlyInAnyOrder("health", "info");
    }

    @Test
    void bothInfrastructureIndicatorsAreUp(@Autowired HealthEndpoint health) {
        assertThat(health.healthForPath("db").getStatus()).isEqualTo(Status.UP);
        assertThat(health.healthForPath("redis").getStatus()).isEqualTo(Status.UP);
    }

    @Test
    void publicHealthIsUpWithoutInfrastructureDetails(@Autowired ObjectMapper mapper) throws Exception {
        var response = get("/actuator/health");
        assertThat(response.statusCode()).isEqualTo(200);
        var health = mapper.readTree(response.body());
        assertThat(health.path("status").asString()).isEqualTo("UP");
        assertThat(health.has("components")).isFalse();
        assertThat(health.has("details")).isFalse();
    }

    @Test
    void anonymousRequestsCannotReadInfoOrConfiguration() throws Exception {
        assertThat(get("/actuator/info").statusCode()).isEqualTo(401);
        assertThat(get("/actuator/env").statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> get(String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Accept", "application/json").timeout(Duration.ofSeconds(10)).build();
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test
    void concurrentRetentionLeavesRecentRecords(@Autowired com.ratelimitx.analytics.LogStore store,
                                                  @Autowired JdbcTemplate jdbc) throws Exception {
        jdbc.update("""
                INSERT INTO request_logs(method,status_code,latency_ms,outcome,created_at)
                SELECT 'GET',404,1,'ROUTE_MISS', now() - (n - 0.5) * interval '1 day' FROM generate_series(1, 12) n
                """);
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> store.expire(7));
            var second = pool.submit(() -> store.expire(7));
            assertThat(first.get() + second.get()).isEqualTo(5);
        }
        assertThat(jdbc.queryForObject("select count(*) from request_logs where method='GET' and outcome='ROUTE_MISS'",
                Integer.class)).isEqualTo(7);
    }
}
