package temporal.client.apache;

import org.apache.hc.client5.http.HttpRoute;
import org.apache.hc.client5.http.async.methods.*;
import org.apache.hc.client5.http.impl.async.*;
import org.apache.hc.client5.http.impl.nio.PoolingAsyncClientConnectionManager;
import org.apache.hc.client5.http.nio.AsyncConnectionEndpoint;
import org.apache.hc.core5.concurrent.FutureCallback;
import org.apache.hc.core5.http2.HttpVersionPolicy;
import org.apache.hc.core5.reactor.*;
import org.apache.hc.core5.util.*;
import temporal.config.Sockets;
import temporal.launcher.RuntimeOptions;
import temporal.telemetry.Trace;

import java.io.IOException;
import java.net.SocketAddress;
import java.nio.channels.SocketChannel;
import java.util.Map;
import java.util.concurrent.*;

final class Async implements AutoCloseable, IOSessionListener {
    private final RuntimeOptions runtime;
    private final Map<SocketAddress,Trace> sockets = new ConcurrentHashMap<>();
    private final Map<String,Exchange> pending = new ConcurrentHashMap<>();
    private final Map<AsyncConnectionEndpoint,Exchange> leases = new ConcurrentHashMap<>();
    private final CloseableHttpAsyncClient client;
    final PoolingAsyncClientConnectionManager pool;

    Async(RuntimeOptions runtime) {
        this.runtime = runtime;
        pool = new PoolingAsyncClientConnectionManager() {
            @Override public Future<AsyncConnectionEndpoint> lease(String id, HttpRoute route, Object state,
                    Timeout timeout, FutureCallback<AsyncConnectionEndpoint> callback) {
                Exchange x = pending.remove(id);
                x.acquiring();
                return super.lease(id, route, state, timeout, new FutureCallback<>() {
                    public void completed(AsyncConnectionEndpoint endpoint) {
                        leases.put(endpoint, x);
                        x.acquired(endpoint.isConnected());
                        callback.completed(endpoint);
                    }
                    public void failed(Exception e) {
                        x.events.event(x.trace, "acquisitionFailed", x.start, "error", Map.of("error", e.toString()));
                        callback.failed(e);
                    }
                    public void cancelled() {
                        x.events.emit(x.trace, "acquisitionCancelled");
                        callback.cancelled();
                    }
                });
            }

            @Override public void release(AsyncConnectionEndpoint endpoint, Object state, TimeValue keepAlive) {
                Exchange x = leases.remove(endpoint);
                super.release(endpoint, state, keepAlive);
                if (x != null) x.events.emit(x.trace, "connectionReleased");
            }
        };
        pool.setConnectionConfigResolver(route -> ApacheClient.connection(runtime));
        var reactor = IOReactorConfig.custom()
                .setSelectInterval(TimeValue.ofMilliseconds(runtime.control.snapshot().reactor().selectIntervalMs()))
                .build();
        client = HttpAsyncClients.custom().setIOReactorConfig(reactor).setConnectionManager(pool).setIOSessionListener(this)
                .setVersionPolicy(HttpVersionPolicy.FORCE_HTTP_1)
                .disableAutomaticRetries().disableRedirectHandling().disableCookieManagement()
                .addExecInterceptorFirst("trace", (request, entity, scope, chain, callback) -> {
                    Exchange x = Exchange.from(scope.clientContext);
                    pending.put(scope.exchangeId, x);
                    try { chain.proceed(request, entity, scope, callback); }
                    finally { pending.remove(scope.exchangeId); }
                })
                .addRequestInterceptorFirst((request, entity, ctx) -> {
                    Exchange x = Exchange.from(ctx);
                    if (x.context.getEndpointDetails() != null)
                        x.sending(sockets, x.context.getEndpointDetails().getLocalAddress());
                })
                .addResponseInterceptorFirst((response, entity, ctx) -> {
                    Exchange x = Exchange.from(ctx);
                    if (x.trace.connectionId() == null && x.context.getEndpointDetails() != null)
                        x.sending(sockets, x.context.getEndpointDetails().getLocalAddress());
                    Exchange.headers(response, entity, ctx);
                }).build();
        client.start();
        System.out.println("Apache jars "+HttpAsyncClients.class.getProtectionDomain().getCodeSource().getLocation()+" "+Timeout.class.getProtectionDomain().getCodeSource().getLocation());
    }

    Runnable start(Exchange x, String url) {
        var request = SimpleHttpRequest.create("GET", url);
        x.prepare(request);
        var future = client.execute(request, x.context, new FutureCallback<>() {
            public void completed(SimpleHttpResponse response) {
                x.body(response.getBody() == null ? 0 : response.getBodyBytes().length);
                x.complete(null);
            }
            public void failed(Exception e) { x.complete(e); }
            public void cancelled() { x.complete(new CancellationException()); }
        });
        return () -> {
            String dep="unknown";
            try {
                var field=future.getClass().getDeclaredField("dependencyRef");
                field.setAccessible(true);
                Object target=((java.util.concurrent.atomic.AtomicReference<?>)field.get(future)).get();
                dep=target==null?"none":target.getClass().getName()+"#"+System.identityHashCode(target);
            } catch(Exception err){dep=err.toString();}
            long before=System.nanoTime();
            boolean accepted=future.cancel(true);
            long after=System.nanoTime();
            x.events.event(x.trace, "cancelReturn", before, "observed", Map.of("before",before,"after",after,"accepted",accepted,"dep",dep));
        };
    }

    public void connected(IOSession session) {
        var config = runtime.control.snapshot();
        var trace = new Trace(runtime.experiment, null, session.getId(), config.version());
        try {
            if (!(session.channel() instanceof SocketChannel channel))
                throw new IOException("SocketChannel unavailable");
            var effective = Sockets.apply(channel.socket(), config.tcp());
            sockets.put(session.getLocalAddress(), trace);
            runtime.telemetry.event(trace, "connectionOpened", 0, "ok",
                    Map.of("requested", config.tcp(), "effective", effective,"port",channel.socket().getLocalPort()));
        } catch (IOException | RuntimeException e) {
            runtime.telemetry.event(trace, "socketFailure", 0, "error", Map.of("error", e.toString()));
            session.close();
        }
    }

    public void disconnected(IOSession session) {
        Trace trace = sockets.values().stream()
            .filter(t -> session.getId().equals(t.connectionId())).findFirst().orElse(null);
        if (trace!=null) sockets.values().remove(trace);
        if (trace != null) runtime.telemetry.emit(trace, "connectionClosed");
    }

    public void startTls(IOSession session) {}
    public void inputReady(IOSession session) {}
    public void outputReady(IOSession session) {}
    public void timeout(IOSession session) {
        Trace trace = session.getLocalAddress()==null?null:sockets.get(session.getLocalAddress());
        if (trace != null) runtime.telemetry.emit(trace, "sessionTimeout");
    }
    public void exception(IOSession session, Exception error) {
        Trace trace = session.getLocalAddress()==null?null:sockets.get(session.getLocalAddress());
        if (trace != null) runtime.telemetry.event(trace, "sessionFailure", 0, "error", Map.of("error", error.toString()));
    }
    public void close() throws IOException { client.close(); }
}
