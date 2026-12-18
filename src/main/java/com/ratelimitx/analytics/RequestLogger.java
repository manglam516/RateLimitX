package com.ratelimitx.analytics;

import java.util.*;
import java.util.concurrent.*;
import io.micrometer.core.instrument.*;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class RequestLogger {
    private final ArrayBlockingQueue<RequestEvent> queue;
    private final LogStore store;
    private final int batchSize;
    private final long flushNanos;
    private final int retentionDays;
    private final Counter dropped;
    private final Counter writesFailed;
    private final Counter cleanupFailed;
    private final Thread worker;
    private volatile boolean running;
    private volatile boolean abandon;

    RequestLogger(LogStore store, MeterRegistry meters,
                  @Value("${analytics.queue-capacity}") int capacity,
                  @Value("${analytics.batch-size}") int batchSize,
                  @Value("${analytics.flush-ms}") int flushMs,
                  @Value("${analytics.retention-days}") int retentionDays) {
        if (capacity < 1 || capacity > 1000000 || batchSize < 1 || batchSize > 10000
                || flushMs < 1 || flushMs > 60000 || retentionDays < 1 || retentionDays > 3650)
            throw new IllegalArgumentException("Invalid analytics bounds");
        this.store = store;
        this.batchSize = Math.min(capacity, batchSize);
        this.flushNanos = TimeUnit.MILLISECONDS.toNanos(flushMs);
        this.retentionDays = retentionDays;
        queue = new ArrayBlockingQueue<>(capacity);
        dropped = meters.counter("ratelimitx.logs.dropped");
        writesFailed = meters.counter("ratelimitx.logs.failures", "operation", "insert");
        cleanupFailed = meters.counter("ratelimitx.logs.failures", "operation", "retention");
        meters.gauge("ratelimitx.logs.queued", queue, Queue::size);
        worker = Thread.ofPlatform().name("request-log-writer").daemon().unstarted(this::consume);
    }

    @PostConstruct
    void start() {
        running = true;
        worker.start();
    }

    synchronized void offer(RequestEvent event) {
        if (!running || !queue.offer(event)) dropped.increment();
    }

    private void consume() {
        var batch = new ArrayList<RequestEvent>(batchSize);
        while (!abandon && (running || !queue.isEmpty())) {
            try {
                var first = queue.poll(100, TimeUnit.MILLISECONDS);
                if (first == null) continue;
                batch.add(first);
                long deadline = System.nanoTime() + flushNanos;
                while (batch.size() < batchSize) {
                    queue.drainTo(batch, batchSize - batch.size());
                    long wait = deadline - System.nanoTime();
                    if (!running || batch.size() == batchSize || wait <= 0) break;
                    var next = queue.poll(Math.min(wait, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
                    if (next != null) batch.add(next);
                }
                store.insert(batch);
            } catch (InterruptedException interrupted) {
                dropped.increment(batch.size());
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException failed) {
                writesFailed.increment();
                dropped.increment(batch.size());
            } finally {
                batch.clear();
            }
        }
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    void cleanup() {
        try {
            // Bound each run while allowing catch-up after downtime.
            for (int i = 0; i < 20 && running; i++)
                if (store.expire(retentionDays) < 10000) break;
        } catch (RuntimeException failed) {
            cleanupFailed.increment();
        }
    }

    @PreDestroy
    void stop() {
        // Close admission atomically with offer. Never hold this monitor during I/O or join.
        synchronized (this) {
            running = false;
        }
        try {
            worker.join(3000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        if (worker.isAlive()) {
            abandon = true;
            worker.interrupt();
            while (queue.poll() != null) dropped.increment();
        }
    }
}
