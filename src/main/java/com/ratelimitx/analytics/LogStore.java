package com.ratelimitx.analytics;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class LogStore {
    private final JdbcTemplate jdbc;

    LogStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(timeout = 3)
    public void insert(List<RequestEvent> batch) {
        jdbc.batchUpdate("""
                INSERT INTO request_logs(user_id, route_id, method, status_code, latency_ms, outcome, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, batch, batch.size(), (statement, event) -> {
            statement.setObject(1, event.userId());
            statement.setObject(2, event.routeId());
            statement.setString(3, event.method());
            statement.setInt(4, event.status());
            statement.setBigDecimal(5, BigDecimal.valueOf(event.micros(), 3));
            statement.setString(6, event.outcome());
            statement.setTimestamp(7, Timestamp.from(event.createdAt()));
        });
    }

    @Transactional(timeout = 5)
    public int expire(int days) {
        return jdbc.update("""
                DELETE FROM request_logs WHERE id IN (
                    SELECT id FROM request_logs WHERE created_at < now() - ? * interval '24 hours'
                    ORDER BY created_at LIMIT 10000 FOR UPDATE SKIP LOCKED
                )
                """, days);
    }
}
