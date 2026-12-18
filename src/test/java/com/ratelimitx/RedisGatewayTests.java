package com.ratelimitx;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.*;

class RedisGatewayTests extends ManagementTest {
    private static final AtomicInteger hits = new AtomicInteger();
    private static HttpServer server;
    private static String origin;
    @Autowired StringRedisTemplate template;

    @DynamicPropertySource
    static void backend(DynamicPropertyRegistry properties) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                hits.incrementAndGet();
                exchange.sendResponseHeaders(500, -1);
            }
        });
        server.start();
        origin = "http://127.0.0.1:" + server.getAddress().getPort();
        properties.add("gateway.origins", () -> origin);
    }

    @AfterAll
    static void closeServer() {
        server.stop(0);
    }

    private HttpResponse<Void> forward(String credential) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/gateway/shared"))
                .header("X-API-Key", credential).build();
        return client.send(request, HttpResponse.BodyHandlers.discarding());
    }

    @Test
    void gatewayChargesFailuresAndFailsClosedWithoutQuotaHeaders() throws Exception {
        String admin = login(ADMIN_EMAIL), owner = user();
        String first = raw(create(owner)), second = raw(create(owner));
        var policy = authentication.authenticate(first).policy();
        String key = "ratelimit:user:" + policy.userId();
        call("POST", "/api/v1/admin/routes", admin,
                Map.of("name", "Example", "pathPrefix", "/gateway/shared", "targetUrl", origin), 201);
        var charged = forward(first);
        assertThat(charged.statusCode()).isEqualTo(500);
        assertThat(charged.headers().firstValue("X-RateLimit-Remaining")).contains("9");
        var hash = template.opsForHash();
        long timestamp = Long.parseLong((String) hash.get(key, "last_refill_ms"));
        hash.putAll(key, Map.of("tokens", "900000", "last_refill_ms", Long.toString(timestamp + 60000)));
        call("PATCH", "/api/v1/admin/users/" + policy.userId() + "/plan", admin,
                Map.of("planId", planId("PRO")), 200);
        var denied = forward(second);
        assertThat(denied.statusCode()).isEqualTo(429);
        assertThat(denied.headers().firstValue("X-RateLimit-Limit")).contains("50");
        assertThat(denied.headers().firstValue("X-RateLimit-Remaining")).contains("0");
        assertThat(denied.headers().firstValue("Retry-After")).isPresent();
        hash.delete(key, "tokens");
        var failed = forward(first);
        assertThat(failed.statusCode()).isEqualTo(503);
        for (String header : new String[]{"Retry-After", "X-RateLimit-Limit", "X-RateLimit-Remaining",
                "X-RateLimit-Refill-Rate"})
            assertThat(failed.headers().firstValue(header)).isEmpty();
        assertThat(hits.get()).isOne();
        call("GET", KEYS, owner, null, 200);
        assertThat(forward("invalid").statusCode()).isEqualTo(401);
        call("GET", "/gateway/unknown", null, null, 404);
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (jdbc.queryForObject("SELECT count(*) FROM request_logs", Integer.class) < 5
                && System.nanoTime() < deadline) Thread.sleep(25);
        assertThat(jdbc.queryForList("SELECT outcome FROM request_logs", String.class))
                .containsExactlyInAnyOrder("UPSTREAM_ERROR", "RATE_LIMITED", "LIMITER_UNAVAILABLE",
                        "AUTH_FAILURE", "ROUTE_MISS");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM request_logs WHERE user_id=? AND route_id IS NOT NULL",
                Integer.class, policy.userId())).isEqualTo(3);
        var metrics = call("GET", "/api/v1/analytics/summary", owner, null, 200).get("metrics");
        assertThat(metrics.get("totalRequests").asInt()).isEqualTo(3);
        assertThat(metrics.get("admittedRequests").asInt()).isOne();
        assertThat(metrics.get("rateLimitedRequests").asInt()).isOne();
    }
}
