/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal.client.apache;

import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.core5.pool.ConnPoolControl;
import org.apache.hc.core5.util.*;
import temporal.launcher.RuntimeOptions;

import java.net.URI;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ApacheClient implements AutoCloseable {
    private final RuntimeOptions runtime;
    private final String url;
    private final Classic classic;
    private final Async async;
    private final ConnPoolControl<?> pool;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledThreadPoolExecutor timers = new ScheduledThreadPoolExecutor(2);
    private final AtomicBoolean closed = new AtomicBoolean();

    public ApacheClient(RuntimeOptions runtime) {
        this.runtime = runtime;
        url = runtime.option("url", "http://127.0.0.1:8080/");
        if (!"http".equals(URI.create(url).getScheme())) throw new IllegalArgumentException("HTTP only");
        if (!java.util.Set.of("classic", "async").contains(runtime.implementation)) throw new IllegalArgumentException(runtime.implementation);
        classic = runtime.implementation.equals("classic") ? new Classic(runtime) : null;
        async = classic == null ? new Async(runtime) : null;
        pool = classic != null ? classic.pool : async.pool;
        runtime.statistics = () -> pool.getTotalStats().toString();
        var registry = runtime.telemetry.registry;
        if (registry != null) {
            registry.gauge("pool.available", pool, p -> p.getTotalStats().getAvailable());
            registry.gauge("pool.leased", pool, p -> p.getTotalStats().getLeased());
            registry.gauge("pool.pending", pool, p -> p.getTotalStats().getPending());
            registry.gauge("pool.max", pool, p -> p.getTotalStats().getMax());
            registry.gauge("scheduler.active", timers, ScheduledThreadPoolExecutor::getActiveCount);
        }
        timers.setRemoveOnCancelPolicy(true);
        limits();
        timers.scheduleWithFixedDelay(this::evict, 100, 100, TimeUnit.MILLISECONDS);
    }

    static ConnectionConfig connection(RuntimeOptions runtime) {
        var config = runtime.control.snapshot();
        var builder = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.ofMilliseconds(config.http().connectMs()))
                .setSocketTimeout(Timeout.ofMilliseconds(config.http().socketReadMs()));
        if (config.pool().ttlMs() > 0) builder.setTimeToLive(TimeValue.ofMilliseconds(config.pool().ttlMs()));
        return builder.build();
    }

    private synchronized void limits() {
        var config = runtime.control.snapshot().pool();
        pool.setMaxTotal(config.maxTotal());
        pool.setDefaultMaxPerRoute(config.maxPerRoute());
    }

    private void evict() {
        int idle = runtime.control.snapshot().pool().evictIdleMs();
        if (idle > 0) pool.closeIdle(TimeValue.ofMilliseconds(idle));
        pool.closeExpired();
    }

    public Future<?> submit() {
        return workers.submit(() -> {
            limits();
            var x = new Exchange(runtime);
            var cancellation = new CompletableFuture<Runnable>();
            int deadline = x.config.app().deadlineMs();
            var alarm = deadline == 0 ? null : timers.schedule(() -> x.deadline(() -> cancellation.thenAccept(Runnable::run)),
                    TimeUnit.MILLISECONDS.toNanos(deadline) - (System.nanoTime() - x.start), TimeUnit.NANOSECONDS);
            try {
                try {
                    cancellation.complete(classic != null ? classic.start(x, url, workers) : async.start(x, url));
                } catch (RuntimeException e) {
                    x.complete(e);
                }
                x.await();
            } finally {
                if (alarm != null) alarm.cancel(false);
            }
            return null;
        });
    }

    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        timers.shutdownNow();
        try { if (classic != null) classic.close(); else async.close(); } catch (Exception e) { e.printStackTrace(); }
        workers.shutdownNow();
    }
}
