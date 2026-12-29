/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal.client.apache;

import org.apache.hc.client5.http.HttpRoute;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.*;
import org.apache.hc.client5.http.impl.io.*;
import org.apache.hc.client5.http.io.*;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.pool.*;
import org.apache.hc.core5.util.*;
import temporal.config.Sockets;
import temporal.launcher.RuntimeOptions;
import temporal.telemetry.Trace;

import org.apache.hc.core5.http.*;
import org.apache.hc.core5.http.impl.Http1StreamListener;
import org.apache.hc.core5.http.impl.io.HttpRequestExecutor;
import java.io.IOException;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

final class Classic implements AutoCloseable {
    private final ThreadLocal<Exchange> active = new ThreadLocal<>();
    private final Map<SocketAddress,Trace> sockets = new ConcurrentHashMap<>();
    private final Map<ConnectionEndpoint, Exchange> leases = new ConcurrentHashMap<>();
    private final CloseableHttpClient client;
    final PoolingHttpClientConnectionManager pool;

    Classic(RuntimeOptions runtime) {
        var operator = new DefaultHttpClientConnectionOperator(proxy -> new Socket() {
            private Trace connection;
            private SocketAddress address;

            @Override public void connect(SocketAddress remote, int timeout) throws IOException {
                var config = runtime.control.snapshot();
                var x = active.get();
                connection = new Trace(x.trace.experimentId(), x.trace.requestId(),
                        UUID.randomUUID().toString(), config.version());
                x.trace = x.trace.connected(connection.connectionId());
                long start = System.nanoTime();
                try {
                    var effective = Sockets.apply(this, config.tcp());
                    super.connect(remote, timeout);
                    address = getLocalSocketAddress();
                    sockets.put(address, connection);
                    runtime.telemetry.event(connection, "connectionOpened", start, "ok",
                            Map.of("requested", config.tcp(), "effective", effective));
                } catch (IOException | RuntimeException e) {
                    runtime.telemetry.event(connection, "connectFailure", start, "error", Map.of("error", e.toString()));
                    throw e;
                }
            }

            @Override public synchronized void close() throws IOException {
                super.close();
                if (address != null && sockets.remove(address, connection))
                    runtime.telemetry.emit(connection, "connectionClosed");
            }
        }, null, null, scheme -> null);

        pool = new PoolingHttpClientConnectionManager(operator, PoolConcurrencyPolicy.STRICT,
                PoolReusePolicy.LIFO, TimeValue.NEG_ONE_MILLISECOND, ManagedHttpClientConnectionFactory.INSTANCE) {
            @Override public LeaseRequest lease(String id, HttpRoute route, Timeout timeout, Object state) {
                Exchange x = active.get();
                x.acquiring();
                LeaseRequest delegate = super.lease(id, route, timeout, state);
                return new LeaseRequest() {
                    public boolean cancel() { return delegate.cancel(); }
                    public ConnectionEndpoint get(Timeout wait)
                            throws InterruptedException, ExecutionException, TimeoutException {
                        try {
                            var endpoint = delegate.get(wait);
                            leases.put(endpoint, x);
                            x.acquired(endpoint.isConnected());
                            return endpoint;
                        } catch (Exception e) {
                            x.events.event(x.trace, "acquisitionFailed", x.start, "error", Map.of("error", e.toString()));
                            throw e;
                        }
                    }
                };
            }

            @Override public void release(ConnectionEndpoint endpoint, Object state, TimeValue keepAlive) {
                Exchange x = leases.remove(endpoint);
                super.release(endpoint, state, keepAlive);
                if (x != null) x.events.emit(x.trace, "connectionReleased");
            }
        };
        pool.setConnectionConfigResolver(route -> ApacheClient.connection(runtime));
        client = HttpClients.custom().setConnectionManager(pool)
                .disableAutomaticRetries().disableRedirectHandling().disableCookieManagement()
                .setRequestExecutor(HttpRequestExecutor.builder().withHttp1StreamListener(new Http1StreamListener() {
                    public void onRequestHead(HttpConnection connection, HttpRequest request) {
                        active.get().sending(sockets, connection.getLocalAddress());
                    }
                    public void onResponseHead(HttpConnection connection, HttpResponse response) {}
                    public void onExchangeComplete(HttpConnection connection, boolean reusable) {}
                }).build())
                .addResponseInterceptorFirst(Exchange::headers).build();
    }

    Runnable start(Exchange x, String url, ExecutorService executor) {
        var request = new HttpGet(url);
        x.prepare(request);
        executor.submit(() -> {
            active.set(x);
            try {
                client.execute(request, x.context, response -> {
                    x.body(response.getEntity() == null ? 0 : EntityUtils.toByteArray(response.getEntity()).length);
                    return null;
                });
                x.complete(null);
            } catch (Throwable e) {
                x.complete(e);
            } finally {
                active.remove();
            }
        });
        return request::cancel;
    }

    public void close() throws IOException { client.close(); }
}
