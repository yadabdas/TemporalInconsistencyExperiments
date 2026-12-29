/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal.client.apache;

import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.http.*;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.util.*;
import temporal.config.Config;
import temporal.launcher.RuntimeOptions;
import temporal.telemetry.*;

import java.net.SocketAddress;
import java.util.*;
import java.util.concurrent.*;

final class Exchange {
    final Telemetry events;
    final Config config;
    final HttpClientContext context = HttpClientContext.create();
    final long start = System.nanoTime();
    final CompletableFuture<Void> result = new CompletableFuture<>();
    volatile Trace trace;
    private volatile boolean reuse;
    private long acquisitionStart;

    void acquiring() {
        acquisitionStart = System.nanoTime();
        events.emit(trace, "acquisitionStart");
    }

    Exchange(RuntimeOptions runtime) {
        events = runtime.telemetry;
        config = runtime.control.snapshot();
        trace = new Trace(runtime.experiment, UUID.randomUUID().toString(), null, config.version());
        events.emit(trace, "requestStart");
        context.setAttribute("exchange", this);
        var builder = RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.ofMilliseconds(config.pool().acquireMs()))
                .setConnectionKeepAlive(TimeValue.ofMilliseconds(config.http().keepAliveMs()))
                .setHardCancellationEnabled(true);
        if (config.http().responseMs() > 0)
            builder.setResponseTimeout(Timeout.ofMilliseconds(config.http().responseMs()));
        context.setRequestConfig(builder.build());
    }

    void prepare(HttpRequest request) {
        request.setHeader("X-Experiment-Id", trace.experimentId());
        request.setHeader("X-Request-Id", trace.requestId());
    }

    static Exchange from(HttpContext context) { return (Exchange) context.getAttribute("exchange"); }

    void acquired(boolean connected) {
        reuse = connected;
        events.event(trace, "acquisitionComplete", acquisitionStart, "ok", Map.of("connected", connected));
    }

    void sending(Map<SocketAddress,Trace> sockets, SocketAddress local) {
        Trace connection = sockets.get(local);
        if (connection != null) {
            trace = trace.connected(connection.connectionId());
            events.event(trace, reuse ? "connectionReused" : "connectionAssigned", 0, "ok",
                    Map.of("connectionVersion", connection.version()));
        } else events.emit(trace, "connectionUnknown");
    }

    static void headers(HttpResponse response, EntityDetails entity, HttpContext context) {
        Exchange x = from(context);
        x.events.event(x.trace, "responseHeaders", x.start, "ok", Map.of("status", response.getCode()));
    }

    void body(int bytes) {
        events.event(trace, "bodyComplete", start, "ok", Map.of("bytes", bytes));
        events.bytes(bytes);
    }

    synchronized void complete(Throwable failure) {
        if (failure == null) result.complete(null);
        else result.completeExceptionally(failure);
    }

    void deadline(Runnable cancel) {
        synchronized (this) {
            if (result.isDone()) return;
            events.emit(trace, "deadlineExpired");
            events.emit(trace, "cancellationStart");
            result.completeExceptionally(new TimeoutException("Application deadline"));
        }
        cancel.run();
    }

    void await() throws InterruptedException {
        try {
            result.get();
            events.event(trace, "callerComplete", start, "ok", Map.of());
        } catch (ExecutionException | CancellationException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            boolean timeout = cause instanceof org.apache.hc.core5.http.ConnectionRequestTimeoutException
                    || cause instanceof TimeoutException || cause instanceof java.net.SocketTimeoutException;
            if (timeout) events.event(trace, "timeout", start, "timeout", Map.of("exception", cause.toString()));
            events.event(trace, "callerComplete", start, timeout ? "timeout" : "error",
                    Map.of("exception", cause.toString()));
        }
    }
}
