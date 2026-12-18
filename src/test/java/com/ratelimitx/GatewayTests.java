package com.ratelimitx;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.*;

class GatewayTests extends ManagementTest {
    @org.springframework.boot.test.context.TestConfiguration
    static class InspectPrincipal {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        com.ratelimitx.ratelimit.InMemoryTokenBucket referenceLimiter() {
            return new com.ratelimitx.ratelimit.InMemoryTokenBucket(nanos::get);
        }

        @org.springframework.context.annotation.Bean
        jakarta.servlet.Filter observeGateway() {
            return (req, res, chain) -> {
                var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
                if (auth != null && auth.getPrincipal() instanceof com.ratelimitx.gateway.GatewayAuthenticationFilter.Context c)
                    observed = c;
                chain.doFilter(req, res);
            };
        }
    }

    static volatile com.ratelimitx.gateway.GatewayAuthenticationFilter.Context observed;

    static final String ROUTES = "/api/v1/admin/routes";
    static final java.util.concurrent.atomic.AtomicLong nanos = new java.util.concurrent.atomic.AtomicLong();
    static final AtomicInteger hits = new AtomicInteger();
    static final HttpServer product = server("product"), order = server("order"), dead = server("dead");
    static final String PRODUCT = origin(product), ORDER = origin(order), DEAD = origin(dead);

    static String origin(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @DynamicPropertySource
    static void upstreams(DynamicPropertyRegistry props) {
        props.add("gateway.origins", () -> String.join(",", PRODUCT, ORDER, DEAD));
        props.add("gateway.response-ms", () -> 1500);
    }

    @BeforeAll
    static void disconnect() {
        dead.stop(0);
    }

    @AfterAll
    static void cleanup() {
        product.stop(0);
        order.stop(0);
    }

    static HttpServer server(String name) {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/", exchange -> {
                try (exchange) {
                    hits.incrementAndGet();
                    var path = exchange.getRequestURI().getPath();
                    var headers = exchange.getResponseHeaders();
                    headers.add("Connection", "Content-Language");
                    headers.add("Content-Language", "fr");
                    headers.add("Set-Cookie", "example=1");
                    headers.add("Location", ORDER + "/redirected");
                    headers.add("ETag", "\"v1\"");
                    headers.add("Content-Type", "application/octet-stream");
                    int status = switch (path) {
                        case "/400" -> 400;
                        case "/404" -> 404;
                        case "/500" -> 500;
                        case "/redirect" -> 302;
                        default -> 200;
                    };
                    var incoming = exchange.getRequestHeaders();
                    for (var key : List.of("Authorization", "X-API-Key", "Cookie", "X-User-Id",
                            "Proxy-Authorization", "Forwarded", "X-Forwarded-Host", "If-None-Match"))
                        if (incoming.containsKey(key)) status = 418;
                    if (!incoming.getFirst("Host").equals("127.0.0.1:" + server.getAddress().getPort())) status = 418;
                    if (path.equals("/headers") && (!"application/json".equals(incoming.getFirst("Accept"))
                            || !"application/json".equals(incoming.getFirst("Content-Type"))
                            || !"PATCH".equals(exchange.getRequestMethod()))) status = 418;
                    if (path.startsWith("/method/") && !path.equals("/method/" + exchange.getRequestMethod()))
                        status = 418;
                    byte[] body = exchange.getRequestBody().readAllBytes();
                    if (path.equals("/slow")) {
                        try { Thread.sleep(4000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    }
                    if (body.length == 0)
                        body = (name + " " + exchange.getRequestMethod() + " " + exchange.getRequestURI()).getBytes();
                    exchange.sendResponseHeaders(status, exchange.getRequestMethod().equals("HEAD") ? -1 : body.length);
                    if (!exchange.getRequestMethod().equals("HEAD")) exchange.getResponseBody().write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private HttpResponse<byte[]> send(String method, String path, byte[] data, int status, String... headers)
            throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(java.time.Duration.ofSeconds(10));
        if (headers.length > 0) builder.headers(headers);
        var result = client.send(builder.method(method, HttpRequest.BodyPublishers.ofByteArray(data)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(result.statusCode()).as(method + " " + path).isEqualTo(status);
        return result;
    }

    private String get(String path, String key, int status) throws Exception {
        return new String(send("GET", path, new byte[0], status, "X-API-Key", key).body());
    }

    private Map<String, String> route(String path, String target) {
        return Map.of("name", "Demo", "pathPrefix", path, "targetUrl", target);
    }

    @Test
    void adminLifecycleAndOverlaps() throws Exception {
        var admin = login(ADMIN_EMAIL);
        var key = raw(create(user()));
        var path = "/gateway/catalog";
        var config = route(path + "/", PRODUCT);
        call("POST", ROUTES, null, config, 401);
        call("POST", ROUTES, user(), config, 403);
        var created = call("POST", ROUTES, admin, config, 201);
        assertThat(created.get("pathPrefix").asString()).isEqualTo(path);
        call("POST", ROUTES, admin, route(path, ORDER), 409);
        call("GET", ROUTES + "?size=101", admin, null, 400);
        call("GET", ROUTES + "?size=1", admin, null, 200);
        var child = call("POST", ROUTES, admin, route(path + "/special", ORDER), 201);
        var id = ROUTES + "/" + child.get("id").asLong();
        call("GET", id, admin, null, 200);
        call("PATCH", id, admin, Map.of(), 400);
        call("PATCH", id, admin, Map.of("pathPrefix", path), 409);
        assertThat(get(path, key, 200)).isEqualTo("product GET /");
        assertThat(get(path + "/", key, 200)).isEqualTo("product GET /");
        get(path + "XYZ", key, 404);
        assertThat(get(path + "/special/1", key, 200)).isEqualTo("order GET /1");
        for (int i = 0; i < 2; i++) call("DELETE", id, admin, null, 204);
        assertThat(get(path + "/special/1", key, 200)).isEqualTo("product GET /special/1");
        call("PATCH", id, admin, Map.of("enabled", true, "targetUrl", PRODUCT), 200);
        assertThat(get(path + "/special/1", key, 200)).isEqualTo("product GET /1");
        call("GET", ROUTES + "/999999", admin, null, 404);
    }

    @Test
    void rejectsInvalidConfiguration() throws Exception {
        var admin = login(ADMIN_EMAIL);
        for (String path : List.of("/", "/gateway", "/gateway/", "/api/v1/admin", "/gateway/..",
                "/gateway/a//b", "/gateway/*", "/gateway/a?b", "/gateway/a#f", "/gateway/%2e"))
            call("POST", ROUTES, admin, route(path, PRODUCT), 400);
        for (String url : List.of("http://169.254.169.254:80", "http://invalid.example:80",
                "http://127.0.0.1:1", "file:///tmp", PRODUCT + "/path", PRODUCT + "?q", PRODUCT + "#f",
                PRODUCT.replace("://", "://user@")))
            call("POST", ROUTES, admin, route("/gateway/test", url), 400);
    }

    @Test
    void concurrentCreation() throws Exception {
        var admin = login(ADMIN_EMAIL);
        byte[] body = json.writeValueAsBytes(route("/gateway/race", PRODUCT));
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + ROUTES))
                .header("Authorization", "Bearer " + admin).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        var a = client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
        var b = client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
        assertThat(List.of(a.get().statusCode(), b.get().statusCode())).containsExactlyInAnyOrder(201, 409);
    }

    @Test
    void credentialSeparation() throws Exception {
        var token = user();
        var created = create(token);
        var key = raw(created);
        String path = "/gateway/secure";
        var route = call("POST", ROUTES, login(ADMIN_EMAIL), route(path, PRODUCT), 201);
        send("GET", path, new byte[0], 401);
        send("GET", path, new byte[0], 401, "Authorization", "Bearer " + token);
        send("GET", path, new byte[0], 401, "X-API-Key", key, "X-API-Key", key);
        send("GET", ROUTES, new byte[0], 401, "X-API-Key", key);
        get(path, "invalid", 401);
        get(path, "rlx_" + "A".repeat(43), 401);
        get(path, "x".repeat(500), 401);
        get(path, key, 200);
        assertThat(observed.identity()).isEqualTo(authentication.authenticate(key));
        assertThat(observed.route().pathPrefix()).isEqualTo(path);
        assertThat(observed.route().id()).isEqualTo(route.get("id").asLong());
        var first = observed.identity();
        get(path, raw(create(token)), 200);
        assertThat(observed.identity().apiKeyId()).isNotEqualTo(first.apiKeyId());
        assertThat(observed.identity().policy()).isEqualTo(first.policy());
        long owner = observed.identity().policy().userId();
        call("PATCH", "/api/v1/admin/users/" + owner + "/plan", login(ADMIN_EMAIL),
                Map.of("planId", planId("PRO")), 200);
        get(path, key, 200);
        assertThat(observed.identity().policy().planId()).isEqualTo(planId("PRO"));
        assertThat(observed.identity().policy().refillRate()).isEqualTo(10);
        assertThat(observed.identity().policy().burstCapacity()).isEqualTo(50);
        call("DELETE", KEYS + "/" + created.get("id").asLong(), token, null, 204);
        get(path, key, 401);
        get("/gateway/no-route", "invalid", 404);
    }

    @Test
    void forwardsBytesAndStripsHeaders() throws Exception {
        String key = raw(create(user()));
        String path = "/gateway/proxy";
        call("POST", ROUTES, login(ADMIN_EMAIL), route(path, PRODUCT), 201);
        String tail = "/a%20b?currency=INR&v=a%2Bb+z&v=2&url=http%3A%2F%2Fexample.org";
        assertThat(get(path + tail, key, 200)).isEqualTo("product GET " + tail);
        for (String method : List.of("POST", "PUT", "PATCH", "DELETE")) {
            byte[] body = method.equals("POST") ? "{\"a\":1}".getBytes() : new byte[]{0, -1, 98};
            var reply = send(method, path + "/method/" + method, body, 200, "X-API-Key", key, "Authorization", "Bearer invalid",
                    "Cookie", "a=1", "X-User-Id", "1", "Forwarded", "host=example.org",
                    "X-Forwarded-Host", "example.org", "Proxy-Authorization", "example",
                    "Content-Type", method.equals("POST") ? "application/json" : "application/octet-stream");
            assertThat(reply.body()).isEqualTo(body);
            for (String header : List.of("Location", "Set-Cookie", "Content-Language"))
                assertThat(reply.headers().firstValue(header)).isEmpty();
            assertThat(reply.headers().firstValue("ETag")).contains("\"v1\"");
        }
        send("HEAD", path, new byte[0], 200, "X-API-Key", key);
        int previous = hits.get();
        for (String bad : List.of("/%252e", "/%2F", "/%2e%2e", "//example.org", "/../x"))
            get(path + bad, key, 400);
        assertThat(hits.get()).isEqualTo(previous);
        send("POST", path, new byte[1048577], 413, "X-API-Key", key);
    }

    @Test
    void distinguishesTransportFailures() throws Exception {
        var admin = login(ADMIN_EMAIL);
        String key = raw(create(user()));
        String path = "/gateway/errors";
        call("POST", ROUTES, admin, route(path, PRODUCT), 201);
        call("POST", ROUTES, admin, route("/gateway/offline", DEAD), 201);
        get("/gateway/offline", key, 502);
        for (int status : List.of(400, 404, 500))
            assertThat(get(path + "/" + status, key, status)).startsWith("product GET");
        int before = hits.get();
        get(path + "/redirect", key, 302);
        send("POST", path + "/slow", new byte[]{1}, 504, "X-API-Key", key);
        assertThat(hits.get()).isEqualTo(before + 2);
        long deadline = System.nanoTime() + 5_000_000_000L;
        long owner = authentication.authenticate(key).policy().userId();
        String sql = "SELECT outcome FROM request_logs WHERE user_id=?";
        while (jdbc.queryForList(sql, String.class, owner).size() < 6 && System.nanoTime() < deadline)
            Thread.sleep(25);
        assertThat(jdbc.queryForList(sql, String.class, owner)).containsExactlyInAnyOrder(
                "CONNECTION_FAILURE", "UPSTREAM_ERROR", "UPSTREAM_ERROR", "UPSTREAM_ERROR", "SUCCESS", "TIMEOUT");
    }
    @Test
    void concurrentEditsPreserveIndependentFieldsAndSoftDelete() throws Exception {
        String admin = login(ADMIN_EMAIL), key = raw(create(user()));
        String path = "/gateway/edits";
        var created = call("POST", ROUTES, admin, route(path, PRODUCT), 201);
        String url = ROUTES + "/" + created.get("id").asLong();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var name = pool.submit(() -> call("PATCH", url, admin, Map.of("name", "Updated"), 200));
            var origin = pool.submit(() -> call("PATCH", url, admin, Map.of("targetUrl", ORDER), 200));
            name.get();
            origin.get();
        }
        var edited = call("GET", url, admin, null, 200);
        assertThat(edited.get("name").asString()).isEqualTo("Updated");
        assertThat(edited.get("createdAt")).isEqualTo(created.get("createdAt"));
        assertThat(get(path, key, 200)).isEqualTo("order GET /");
        call("DELETE", url, admin, null, 204);
        get(path, key, 404);
        var disabled = call("GET", url, admin, null, 200);
        call("DELETE", url, admin, null, 204);
        assertThat(call("GET", url, admin, null, 200)).isEqualTo(disabled);
        var items = call("GET", ROUTES + "?size=100", admin, null, 200).get("items");
        long previous = 0;
        for (var item : items) {
            assertThat(item.get("id").asLong()).isGreaterThan(previous);
            previous = item.get("id").asLong();
        }
        call("PATCH", url, admin, Map.of("enabled", true), 200);
        assertThat(get(path, key, 200)).isEqualTo("order GET /");
    }

    @Test
    void rechecksDestinationsOnWriteAndDispatch() throws Exception {
        String admin = login(ADMIN_EMAIL), key = raw(create(user()));
        String path = "/gateway/approval";
        long id = call("POST", ROUTES, admin, route(path, PRODUCT), 201).get("id").asLong();
        for (String invalid : List.of("http://10.0.0.1:80", "http://169.254.169.254:80",
                "http://127.0.0.1.example.org:8080", "http://%31%32%37.0.0.1:8080", "http://[",
                "http://127.0.0.1:99999", "https://example.org:443", PRODUCT + "#fragment",
                PRODUCT.replace("://", "://user@"), PRODUCT.replace("http:", "ftp:"))) {
            call("POST", ROUTES, admin, route("/gateway/rejected", invalid), 400);
            call("PATCH", ROUTES + "/" + id, admin, Map.of("targetUrl", invalid), 400);
        }
        get(path, key, 200);
        jdbc.update("update routes set target_url=? where id=?", "http://unapproved.invalid:80", id);
        String error = get(path, key, 502);
        assertThat(error.contains(key) || error.contains("unapproved") || error.contains("trace")).isFalse();
    }

    @Test
    void connectionNominatedFieldAndSpoofedHostNeverReachUpstream() throws Exception {
        var key = raw(create(user()));
        String path = "/gateway/headers";
        call("POST", ROUTES, login(ADMIN_EMAIL), route(path, PRODUCT), 201);
        // A socket lets the test set Host and Connection without relaxing JDK client restrictions.
        try (var socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            var request = "PATCH " + path + "/headers HTTP/1.1\r\nHost: example.org\r\n"
                    + "X-API-Key: " + key + "\r\nConnection: close, If-None-Match\r\nIf-None-Match: test\r\n"
                    + "Content-Type: application/json\r\nAccept: application/json\r\nContent-Length: 2\r\n\r\n{}";
            socket.getOutputStream().write(request.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            assertThat(new BufferedReader(new InputStreamReader(socket.getInputStream())).readLine())
                    .startsWith("HTTP/1.1 200");
        }
    }

    @Test
    void quotaSpansKeysAndRoutesAndChargesFailedExchanges() throws Exception {
        String admin = login(ADMIN_EMAIL), token = user();
        String first = raw(create(token)), second = raw(create(token)), other = raw(create(user()));
        String path = "/gateway/quota", offline = "/gateway/quota-offline";
        call("POST", ROUTES, admin, route(path, PRODUCT), 201);
        call("POST", ROUTES, admin, route(offline, DEAD), 201);
        get(path, "invalid", 401);
        var failed = send("GET", offline, new byte[0], 502, "X-API-Key", first);
        assertThat(failed.headers().firstValue("X-RateLimit-Remaining")).contains("9");
        get(path + "/500", second, 500);
        for (int remaining = 7; remaining >= 0; remaining--) {
            var ok = send("GET", path, new byte[0], 200, "X-API-Key", first);
            assertThat(ok.headers().firstValue("X-RateLimit-Limit")).contains("10");
            assertThat(ok.headers().firstValue("X-RateLimit-Remaining")).contains(Integer.toString(remaining));
            assertThat(ok.headers().firstValue("X-RateLimit-Refill-Rate")).contains("1");
            assertThat(ok.headers().firstValue("Retry-After")).isEmpty();
        }
        int before = hits.get();
        nanos.addAndGet(999_999_999);
        var denied = send("POST", path, new byte[]{1}, 429, "X-API-Key", second);
        assertThat(denied.headers().firstValue("Retry-After")).contains("1");
        assertThat(denied.headers().firstValue("X-RateLimit-Limit")).contains("10");
        assertThat(denied.headers().firstValue("X-RateLimit-Remaining")).contains("0");
        assertThat(denied.headers().firstValue("X-RateLimit-Refill-Rate")).contains("1");
        assertThat(json.readTree(denied.body()).get("status").asInt()).isEqualTo(429);
        assertThat(hits.get()).isEqualTo(before);
        call("GET", KEYS, token, null, 200);
        get(path, other, 200);
        nanos.incrementAndGet();
        get(path, second, 200);
        get(path, first, 429);
    }

    @Test
    void concurrentRequestsShareExactlyOneBurstAcrossRoutesAndKeys() throws Exception {
        String admin = login(ADMIN_EMAIL), owner = user();
        String[] keys = {raw(create(owner)), raw(create(owner))};
        String[] paths = {"/gateway/burst-a", "/gateway/burst-b"};
        call("POST", ROUTES, admin, route(paths[0], PRODUCT), 201);
        call("POST", ROUTES, admin, route(paths[1], ORDER), 201);
        int before = hits.get();
        var calls = new ArrayList<CompletableFuture<HttpResponse<Void>>>();
        for (int i = 0; i < 32; i++) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + paths[i % 2]))
                    .header("X-API-Key", keys[(i / 2) % 2]).build();
            calls.add(client.sendAsync(request, HttpResponse.BodyHandlers.discarding()));
        }
        var remaining = new ArrayList<Integer>();
        for (var call : calls) {
            var response = call.get(15, TimeUnit.SECONDS);
            int balance = Integer.parseInt(response.headers().firstValue("X-RateLimit-Remaining").orElseThrow());
            if (response.statusCode() == 200) {
                remaining.add(balance);
            } else {
                assertThat(response.statusCode()).isEqualTo(429);
                assertThat(balance).isZero();
                assertThat(response.headers().firstValue("Retry-After")).contains("1");
            }
        }
        assertThat(remaining).containsExactlyInAnyOrder(0, 1, 2, 3, 4, 5, 6, 7, 8, 9);
        assertThat(hits.get() - before).isEqualTo(10);
        long userId = authentication.authenticate(keys[0]).policy().userId();
        String query = "SELECT count(*) FROM request_logs WHERE user_id=?";
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (jdbc.queryForObject(query, Integer.class, userId) < 32 && System.nanoTime() < deadline)
            Thread.sleep(25);
        assertThat(jdbc.queryForObject(query, Integer.class, userId)).isEqualTo(32);
        assertThat(jdbc.queryForObject(query + " AND outcome='SUCCESS' AND status_code=200",
                Integer.class, userId)).isEqualTo(10);
        assertThat(jdbc.queryForObject(query + " AND outcome='RATE_LIMITED' AND status_code=429",
                Integer.class, userId)).isEqualTo(22);
    }
}
