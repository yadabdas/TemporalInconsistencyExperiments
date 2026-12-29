/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal.server.jetty;

import org.eclipse.jetty.io.*;
import org.eclipse.jetty.server.*;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import temporal.config.*;
import temporal.config.Config.*;
import temporal.launcher.RuntimeOptions;
import temporal.telemetry.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.util.*;
import java.util.concurrent.*;

public final class ExperimentServer extends Handler.Abstract implements AutoCloseable {
    private final RuntimeOptions runtime;
    private final Telemetry events;
    private final Server server = new Server();
    private final Map<EndPoint, Trace> connections = new ConcurrentHashMap<>();
    private final ServerConnector connector;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

    public ExperimentServer(RuntimeOptions runtime) {
        this.runtime = runtime;
        events = runtime.telemetry;
        var http = new HttpConfiguration() {
            @Override public long getIdleTimeout() {
                int ms = runtime.control.snapshot().http().requestIdleMs();
                return ms == 0 ? -1 : ms;
            }
        };
        connector = new ServerConnector(server, new HttpConnectionFactory(http)) {
            @Override protected SocketChannelEndPoint newEndPoint(SocketChannel channel,
                    ManagedSelector selector, SelectionKey key) throws IOException {
                Config config = runtime.control.snapshot();
                var trace = new Trace(runtime.experiment, null, UUID.randomUUID().toString(), config.version());
                try {
                    var effective = Sockets.apply(channel.socket(), config.tcp());
                    var endpoint = super.newEndPoint(channel, selector, key);
                    endpoint.setIdleTimeout(config.http().connectionIdleMs());
                    connections.put(endpoint, trace);
                    events.event(trace, "connectionOpened", 0, "ok", Map.of("requested", config.tcp(),
                            "effective", effective, "idleMs", endpoint.getIdleTimeout()));
                    return endpoint;
                } catch (IOException | RuntimeException e) {
                    events.event(trace, "socketFailure", 0, "error", Map.of("error", e.toString()));
                    throw e;
                }
            }

            @Override protected void onEndPointClosed(EndPoint endpoint) {
                super.onEndPointClosed(endpoint);
                Trace trace = connections.remove(endpoint);
                if (trace != null) events.emit(trace, "connectionClosed");
            }
        };
        connector.setHost(runtime.option("host", "127.0.0.1"));
        connector.setPort(runtime.number("port", 8080));
        server.addConnector(connector);
        server.setHandler(this);
        runtime.statistics = () -> "connections=" + connections.size();
        if (events.registry != null) {
            var pool = (QueuedThreadPool) server.getThreadPool();
            events.registry.gauge("jetty.threads.busy", pool, QueuedThreadPool::getBusyThreads);
            events.registry.gauge("jetty.threads.total", pool, QueuedThreadPool::getThreads);
            events.registry.gauge("jetty.connections", connections, Map::size);
        }
    }

    public void run() throws Exception {
        server.start();
        runtime.ready(connector.getLocalPort(), this::close);
        server.join();
    }

    @Override public boolean handle(Request request, Response response, Callback callback) {
        long start = System.nanoTime();
        Config config = runtime.control.snapshot();
        EndPoint endpoint = request.getConnectionMetaData().getConnection().getEndPoint();
        Trace connection = connections.get(endpoint);
        var headers = request.getHeaders();
        var trace = new Trace(Objects.requireNonNullElse(headers.get("X-Experiment-Id"), runtime.experiment),
                Objects.requireNonNullElseGet(headers.get("X-Request-Id"), () -> UUID.randomUUID().toString()),
                connection.connectionId(), config.version());
        events.event(trace, "requestArrival", 0, "observed", Map.of(
                "connectionVersion", connection.version(), "effectiveIdleMs", endpoint.getIdleTimeout()));
        Request.addCompletionListener(request, failure -> events.event(trace, "requestComplete", start,
                failure == null ? "ok" : "error", Map.of("failure", String.valueOf(failure))));
        workers.submit(() -> {
            try {
                respond(config.app(), trace, endpoint, response);
                events.event(trace, "processingComplete", start, "ok", Map.of());
                callback.succeeded();
            } catch (Exception e) {
                events.event(trace, "processingComplete", start, "error", Map.of("error", e.toString()));
                callback.failed(e);
            }
        });
        return true;
    }

    private void respond(App app, Trace trace, EndPoint endpoint, Response response) throws Exception {
        events.emit(trace, "processingStart");
        Thread.sleep(app.processingMs());
        if (app.mode() == Mode.DELAYED) Thread.sleep(app.responseMs());
        response.setStatus(app.status());
        if (app.closeAfterResponse()) response.getHeaders().put("Connection", "close");
        int size = app.status() == 204 || app.status() == 304 ? 0 : app.payloadBytes();
        if (app.mode() != Mode.CHUNKED) response.getHeaders().put("Content-Length", Integer.toString(size));
        events.emit(trace, "responsePrepared");
        if (app.mode() == Mode.HEADERS) Thread.sleep(app.responseMs());
        events.event(trace, "responseStart", 0, "observed", Map.of("status", app.status()));
        int remaining = size;
        do {
            int n = switch (app.mode()) {
                case CHUNKED -> Math.min(remaining, app.chunkBytes());
                case PARTIAL, ABORT -> remaining == size ? size / 2 : remaining;
                default -> remaining;
            };
            remaining -= n;
            var done = new CompletableFuture<Void>();
            response.write(remaining == 0, ByteBuffer.allocate(n), Callback.from(done));
            done.get();
            events.event(trace, "writeComplete", 0, "ok", Map.of("bytes", n, "last", remaining == 0));
            if (app.mode() == Mode.ABORT) {
                endpoint.close();
                throw new IOException("Intentional incomplete response");
            }
            if (remaining > 0) Thread.sleep(app.mode() == Mode.CHUNKED ? app.intervalMs() : app.responseMs());
        } while (remaining > 0);
        events.bytes(size);
    }

    public void close() {
        workers.shutdownNow();
        try { server.stop(); } catch (Exception e) { e.printStackTrace(); }
    }
}
