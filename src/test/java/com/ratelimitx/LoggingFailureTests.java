package com.ratelimitx;

import java.net.URI;
import java.net.http.*;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import static org.assertj.core.api.Assertions.*;

@TestPropertySource(properties = {"analytics.queue-capacity=1", "analytics.batch-size=1"})
class LoggingFailureTests extends IntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MeterRegistry metrics;

    private void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(20);
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private int rows() {
        return jdbc.queryForObject("SELECT count(*) FROM request_logs", Integer.class);
    }

    private void request(HttpClient client) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/gateway/missing?private=marker"))
                .header("X-API-Key", "sensitive-marker")
                .POST(HttpRequest.BodyPublishers.ofString("private-body")).build();
        var response = client.send(request, HttpResponse.BodyHandlers.discarding());
        assertThat(response.statusCode()).isEqualTo(404);
    }

    @Test
    void fullQueueAndRejectedInsertsDoNotAlterHttpResponses(@Autowired DataSource database) throws Exception {
        var dropped = metrics.get("ratelimitx.logs.dropped").counter();
        var failures = metrics.get("ratelimitx.logs.failures").tag("operation", "insert").counter();
        try (var client = HttpClient.newHttpClient()) {
            try (var lock = database.getConnection(); var statement = lock.createStatement()) {
                lock.setAutoCommit(false);
                statement.execute("LOCK TABLE request_logs IN ACCESS EXCLUSIVE MODE");
                request(client);
                await(() -> jdbc.queryForObject("""
                        SELECT EXISTS (SELECT FROM pg_locks WHERE relation = 'request_logs'::regclass
                        AND mode = 'RowExclusiveLock' AND NOT granted)
                        """, Boolean.class));
                request(client);
                request(client);
                assertThat(dropped.count()).isOne();
                lock.rollback();
            }
            await(() -> rows() == 2);
            jdbc.execute("ALTER TABLE request_logs ADD CONSTRAINT forced_failure CHECK (false) NOT VALID");
            try {
                request(client);
                await(() -> failures.count() == 1 && dropped.count() == 2);
                assertThat(rows()).isEqualTo(2);
            } finally {
                jdbc.execute("ALTER TABLE request_logs DROP CONSTRAINT forced_failure");
            }
            request(client);
            await(() -> rows() == 3);
            assertThat(jdbc.queryForObject("""
                    SELECT bool_and(row_to_json(l)::text NOT LIKE '%marker%' AND
                    row_to_json(l)::text NOT LIKE '%private-body%') FROM request_logs l
                    """, Boolean.class)).isTrue();
        }
    }
}
