/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal.config;

import temporal.telemetry.Telemetry.*;
import java.util.Objects;

public record Config(long version, Tcp tcp, Http http, Pool pool, Reactor reactor, App app, Settings telemetry) {
    public record Tcp(boolean keepAlive, boolean noDelay, int lingerSeconds, int receiveBytes,
                      int sendBytes, int keepIdleSeconds, int keepIntervalSeconds, int keepCount) {}
    public record Http(int connectionIdleMs, int requestIdleMs, int connectMs, int socketReadMs,
                       int responseMs, int keepAliveMs) {}
    public record Pool(int acquireMs, int ttlMs, int evictIdleMs, int maxTotal, int maxPerRoute) {}
    public record Reactor(int selectIntervalMs) {
        public Reactor {
            if (selectIntervalMs < 1) throw new IllegalArgumentException("selectIntervalMs must be positive");
        }
    }
    public enum Mode { IMMEDIATE, DELAYED, HEADERS, PARTIAL, CHUNKED, ABORT }
    public record App(Mode mode, int processingMs, int responseMs, int intervalMs, int chunkBytes,
                      int status, int payloadBytes, boolean closeAfterResponse, int deadlineMs) {}

    public static Config defaults() {
        return new Config(1, new Tcp(false, true, -1, 0, 0, 0, 0, 0),
                new Http(30000, 0, 3000, 5000, 5000, 10000),
                new Pool(2000, 60000, 15000, 20, 10),
                new Reactor(1000),
                new App(Mode.IMMEDIATE, 0, 0, 100, 128, 200, 1024, false, 0),
                new Settings(true, true, "events", Rotation.MINUTE));
    }

    public Config {
        Objects.requireNonNull(reactor);
        Objects.requireNonNull(app.mode);
        Objects.requireNonNull(telemetry.rotation());
        if (version < 1 || telemetry.directory().isBlank() || tcp.lingerSeconds < -1 ||
                tcp.lingerSeconds > 65535 || pool.maxTotal < 1 || pool.maxPerRoute < 1 ||
                pool.maxPerRoute > pool.maxTotal || app.status < 200 || app.status > 599 ||
                app.chunkBytes < 1 || app.payloadBytes > 16777216 ||
                ((app.mode == Mode.PARTIAL || app.mode == Mode.ABORT) && app.payloadBytes < 2))
            throw new IllegalArgumentException("Invalid version, directory, linger, pool limits or response");
        for (int value : new int[]{tcp.receiveBytes, tcp.sendBytes, tcp.keepIdleSeconds,
                tcp.keepIntervalSeconds, tcp.keepCount, http.connectionIdleMs, http.requestIdleMs,
                http.connectMs, http.socketReadMs, http.responseMs, http.keepAliveMs,
                pool.acquireMs, pool.ttlMs, pool.evictIdleMs, app.processingMs, app.responseMs,
                app.intervalMs, app.payloadBytes, app.deadlineMs})
            if (value < 0) throw new IllegalArgumentException("Negative size or interval");
    }
}
