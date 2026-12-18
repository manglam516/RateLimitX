package com.ratelimitx.analytics;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RequestLoggerTests {
    private final LogStore store = mock(LogStore.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final RequestEvent event = new RequestEvent(1L, 1L, "GET", 200, 123, "SUCCESS", Instant.now());

    @Test
    void blockedWriterDoesNotBlockProducerAndFullQueueDropsNewEvents() throws Exception {
        var writing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            writing.countDown();
            release.await(5, TimeUnit.SECONDS);
            return null;
        }).when(store).insert(anyList());
        var logger = new RequestLogger(store, metrics, 1, 1, 1000, 7);
        logger.start();
        try {
            logger.offer(event);
            assertThat(writing.await(2, TimeUnit.SECONDS)).isTrue();
            logger.offer(event);
            logger.offer(event);
            assertThat(metrics.get("ratelimitx.logs.dropped").counter().count()).isEqualTo(1);
        } finally {
            release.countDown();
            logger.stop();
        }
        verify(store, times(2)).insert(anyList());
    }

    @Test
    void failedBatchIsCountedOnceAndShutdownFlushesRemainingEvents() throws Exception {
        var failed = new CountDownLatch(1);
        var sizes = new CopyOnWriteArrayList<Integer>();
        doAnswer(call -> {
            sizes.add(((List<?>) call.getArgument(0)).size());
            if (sizes.size() == 1) {
                failed.countDown();
                throw new IllegalStateException();
            }
            return null;
        }).when(store).insert(anyList());
        var logger = new RequestLogger(store, metrics, 5, 2, 60000, 7);
        logger.start();
        try {
            logger.offer(event);
            logger.offer(event);
            assertThat(failed.await(2, TimeUnit.SECONDS)).isTrue();
            logger.offer(event);
        } finally {
            logger.stop();
        }
        assertThat(sizes).containsExactly(2, 1);
        assertThat(metrics.get("ratelimitx.logs.failures").tag("operation", "insert").counter().count()).isOne();
        assertThat(metrics.get("ratelimitx.logs.dropped").counter().count()).isEqualTo(2);
    }

    @Test
    void shutdownBoundsWaitAndCountsAbandonedAndLateEvents() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            try {
                release.await(12, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return null;
        }).when(store).insert(anyList());
        var logger = new RequestLogger(store, metrics, 2, 1, 100, 7);
        logger.start();
        try {
            logger.offer(event);
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            logger.offer(event);
            long start = System.nanoTime();
            logger.stop();
            assertThat(System.nanoTime() - start).isLessThan(TimeUnit.SECONDS.toNanos(6));
            logger.offer(event);
            assertThat(metrics.get("ratelimitx.logs.dropped").counter().count()).isEqualTo(2);
        } finally {
            release.countDown();
        }
    }

    @Test
    void cleanupUsesConfiguredRetentionAndReportsFailure() {
        when(store.expire(3)).thenThrow(new IllegalStateException());
        var logger = new RequestLogger(store, metrics, 2, 1, 100, 3);
        logger.start();
        try {
            logger.cleanup();
            verify(store).expire(3);
            assertThat(metrics.get("ratelimitx.logs.failures").tag("operation", "retention").counter().count()).isOne();
        } finally {
            logger.stop();
        }
    }
}
