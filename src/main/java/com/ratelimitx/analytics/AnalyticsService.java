package com.ratelimitx.analytics;

import java.math.BigDecimal;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class AnalyticsService {
    record Range(Instant from, Instant to) {
        static Range parse(String from, String to) {
            try {
                Instant end = to == null ? Instant.now() : Instant.parse(to);
                Instant start = from == null ? end.minus(Duration.ofDays(1)) : Instant.parse(from);
                if (start.isBefore(Instant.EPOCH) || end.isAfter(Instant.parse("2100-01-01T00:00:00Z"))
                        || !start.isBefore(end) || Duration.between(start, end).compareTo(Duration.ofDays(31)) > 0)
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
                return new Range(start, end);
            } catch (DateTimeException invalid) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
        }
    }

    record Metrics(long totalRequests, long admittedRequests, long rateLimitedRequests, long errorCount,
                   double rejectionRate, BigDecimal averageLatencyMs) {}
    record Summary(Instant from, Instant to, Metrics metrics) {}
    record Point(Instant bucketStart, Metrics metrics) {}
    record Usage(Instant from, Instant to, String interval, List<Point> buckets) {}

    private static final String COUNTS = """
            count(*) AS total,
            count(*) FILTER (WHERE outcome IN ('SUCCESS','UPSTREAM_ERROR','CONNECTION_FAILURE','TIMEOUT')) AS admitted,
            count(*) FILTER (WHERE outcome = 'RATE_LIMITED') AS rejected,
            count(*) FILTER (WHERE status_code >= 400 AND outcome <> 'RATE_LIMITED') AS errors,
            coalesce(round(avg(latency_ms), 3), 0) AS latency
            FROM request_logs WHERE created_at >= ? AND created_at < ?
            """;
    private final JdbcTemplate jdbc;

    AnalyticsService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private String scope(Long owner) {
        return owner == null ? "" : " AND user_id = ?";
    }

    private Object[] arguments(Range range, Long owner) {
        var from = Timestamp.from(range.from);
        var to = Timestamp.from(range.to);
        return owner == null ? new Object[]{from, to} : new Object[]{from, to, owner};
    }

    private Metrics metrics(ResultSet row) throws SQLException {
        long admitted = row.getLong("admitted"), rejected = row.getLong("rejected");
        long decisions = admitted + rejected;
        return new Metrics(row.getLong("total"), admitted, rejected, row.getLong("errors"),
                decisions == 0 ? 0 : (double) rejected / decisions, row.getBigDecimal("latency"));
    }

    Summary summary(Long owner, Range range) {
        var result = jdbc.queryForObject("SELECT " + COUNTS + scope(owner),
                (row, index) -> metrics(row), arguments(range, owner));
        return new Summary(range.from, range.to, result);
    }

    Usage usage(Long owner, Range range, String interval) {
        if (!Set.of("hour", "day").contains(interval)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String sql = "SELECT date_trunc(?, created_at, 'UTC') AS bucket, " + COUNTS + scope(owner)
                + " GROUP BY 1 ORDER BY 1";
        var args = new ArrayList<Object>();
        args.add(interval);
        Collections.addAll(args, arguments(range, owner));
        var rows = jdbc.query(sql, (row, index) -> new Point(row.getTimestamp("bucket").toInstant(), metrics(row)),
                args.toArray());
        return new Usage(range.from, range.to, interval, rows);
    }
}
