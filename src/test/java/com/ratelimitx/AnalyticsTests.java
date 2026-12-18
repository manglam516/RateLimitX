package com.ratelimitx;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class AnalyticsTests extends ManagementTest {
    private static final String OWNER = "/api/v1/analytics/";
    private static final String ADMIN = "/api/v1/admin/analytics/";
    private static final String WINDOW = "?from=2025-01-01T00:00:00Z&to=2025-01-02T00:00:00Z";

    @Test
    void sqlRollupsUseOwnerAndHalfOpenUtcRanges() throws Exception {
        String first = user(), second = user(), admin = login(ADMIN_EMAIL);
        long one = call("GET", "/api/v1/users/me", first, null, 200).get("id").asLong();
        long two = call("GET", "/api/v1/users/me", second, null, 200).get("id").asLong();
        jdbc.update("""
                INSERT INTO request_logs(user_id, method, status_code, latency_ms, outcome, created_at) VALUES
                (?, 'GET', 200, 1, 'SUCCESS', '2025-01-01T00:00:00Z'),
                (?, 'GET', 429, 2, 'RATE_LIMITED', '2025-01-01T00:59:59Z'),
                (?, 'GET', 429, 3, 'UPSTREAM_ERROR', '2025-01-01T02:00:00+01:00'),
                (?, 'POST', 503, 4, 'LIMITER_UNAVAILABLE', '2025-01-01T23:59:59Z'),
                (?, 'GET', 200, 99, 'SUCCESS', '2025-01-02T00:00:00Z'),
                (?, 'GET', 200, 5, 'SUCCESS', '2025-01-01T01:00:00Z'),
                (NULL, 'GET', 401, 6, 'AUTH_FAILURE', '2025-01-01T01:00:00Z')
                """, one, one, one, one, one, two);
        var metrics = call("GET", OWNER + "summary" + WINDOW + "&userId=" + two, first, null, 200).get("metrics");
        assertThat(metrics.get("totalRequests").asInt()).isEqualTo(4);
        assertThat(metrics.get("admittedRequests").asInt()).isEqualTo(2);
        assertThat(metrics.get("rateLimitedRequests").asInt()).isOne();
        assertThat(metrics.get("errorCount").asInt()).isEqualTo(2);
        assertThat(metrics.get("averageLatencyMs").asDouble()).isEqualTo(2.5);
        assertThat(metrics.get("rejectionRate").asDouble()).isEqualTo(1d / 3);
        var hours = call("GET", OWNER + "usage" + WINDOW, first, null, 200).get("buckets");
        assertThat(hours.size()).isEqualTo(3);
        assertThat(hours.get(1).get("bucketStart").asString()).isEqualTo("2025-01-01T01:00:00Z");
        var all = call("GET", ADMIN + "summary" + WINDOW, admin, null, 200).get("metrics");
        assertThat(all.get("totalRequests").asInt()).isEqualTo(6);
        var days = call("GET", ADMIN + "usage" + WINDOW + "&interval=day", admin, null, 200).get("buckets");
        assertThat(days.size()).isOne();
        assertThat(days.get(0).get("metrics")).isEqualTo(all);
    }

    @Test
    void scopeAndValidationAndEmptyResults() throws Exception {
        String token = user();
        for (String name : new String[]{"summary", "usage"}) {
            call("GET", OWNER + name, null, null, 401);
            call("GET", ADMIN + name, token, null, 403);
            for (String query : new String[]{"?from=bad", "?from=2025-01-02T00:00:00Z&to=2025-01-01T00:00:00Z",
                    "?from=2025-01-01T00:00:00Z&to=2025-05-01T00:00:00Z"})
                call("GET", OWNER + name + query, token, null, 400);
        }
        call("GET", OWNER + "usage?interval=second", token, null, 400);
        var summary = call("GET", OWNER + "summary", token, null, 200).get("metrics");
        assertThat(summary.get("rejectionRate").asDouble()).isZero();
        assertThat(summary.get("averageLatencyMs").asDouble()).isZero();
        assertThat(call("GET", OWNER + "usage", token, null, 200).get("buckets").size()).isZero();
    }
}
