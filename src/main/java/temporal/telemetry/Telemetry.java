/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal.telemetry;

import ch.qos.logback.classic.*;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.rolling.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.binder.jvm.*;
import io.micrometer.prometheusmetrics.*;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

public final class Telemetry implements AutoCloseable {
    public enum Rotation { MINUTE, HOUR, DAY }
    public record Settings(boolean events, boolean metrics, String directory, Rotation rotation) {}
    private record Event(String timestamp, long nanoTime, String instanceId, String component,
                         String experimentId, String requestId, String connectionId, long threadId,
                         long version, String type, Long durationNanos, String outcome, Object attributes) {}

    private final ObjectMapper json = new ObjectMapper();
    private final String instance, component;
    private final Logger logger;
    private final HttpServer endpoint;
    public final PrometheusMeterRegistry registry;
    public final LongAdder completed = new LongAdder();

    public Telemetry(Settings settings, String instance, String component, String implementation,
                     InetSocketAddress address) throws IOException {
        this.instance = instance;
        this.component = component;
        logger = settings.events ? openLog(settings) : null;
        if (settings.metrics) {
            registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
            registry.config().commonTags("instance_id", instance, "component", component, "implementation", implementation);
            new JvmMemoryMetrics().bindTo(registry);
            new JvmThreadMetrics().bindTo(registry);
            endpoint = HttpServer.create(address, 0);
            endpoint.createContext("/metrics", exchange -> {
                try (exchange) {
                    byte[] body = registry.scrape().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            endpoint.start();
        } else {
            registry = null;
            endpoint = null;
        }
    }

    private Logger openLog(Settings settings) throws IOException {
        var context = (LoggerContext) LoggerFactory.getILoggerFactory();
        var log = context.getLogger("events." + instance);
        log.setAdditive(false);
        log.setLevel(Level.INFO);
        var appender = new RollingFileAppender<ILoggingEvent>();
        appender.setContext(context);
        var encoder = new PatternLayoutEncoder();
        encoder.setContext(context);
        encoder.setPattern("%msg%n");
        encoder.setCharset(StandardCharsets.UTF_8);
        encoder.start();
        appender.setEncoder(encoder);
        var policy = new TimeBasedRollingPolicy<ILoggingEvent>();
        policy.setContext(context);
        policy.setParent(appender);
        String format = switch (settings.rotation) {
            case MINUTE -> "yyyy-MM-dd-HH-mm";
            case HOUR -> "yyyy-MM-dd-HH";
            case DAY -> "yyyy-MM-dd";
        };
        policy.setFileNamePattern(Path.of(settings.directory, instance, "events-%d{" + format + ",UTC}.jsonl").toString());
        policy.start();
        appender.setRollingPolicy(policy);
        appender.start();
        if (!appender.isStarted()) throw new IOException("Cannot open event log");
        log.addAppender(appender);
        return log;
    }

    public int port() { return endpoint == null ? -1 : endpoint.getAddress().getPort(); }

    public void emit(Trace trace, String type) {
        event(trace, type, 0, "observed", Map.of());
    }

    public void event(Trace t, String type, long start, String outcome, Object attrs) {
        long now = System.nanoTime();
        if (type.equals("callerComplete") || type.equals("processingComplete")) completed.increment();
        if (type.equals("socketFailure") || type.equals("connectFailure"))
            LoggerFactory.getLogger(Telemetry.class).warn("{} {}", type, attrs);
        if (logger != null) {
            var event = new Event(Instant.now().toString(), now, instance, component, t.experimentId(),
                    t.requestId(), t.connectionId(), Thread.currentThread().threadId(), t.version(), type,
                    start == 0 ? null : now - start, outcome, attrs);
            try {
                logger.info(json.writeValueAsString(event));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        if (registry != null) {
            String[] tags = {"operation", type, "outcome", outcome};
            registry.counter("experimental.events", tags).increment();
            if (start != 0) registry.timer("experimental.elapsed", tags).record(now - start, TimeUnit.NANOSECONDS);
        }
    }

    public void bytes(long count) {
        if (registry != null) io.micrometer.core.instrument.DistributionSummary.builder("experimental.body.bytes")
                .publishPercentileHistogram().register(registry).record(count);
    }

    public void close() {
        if (endpoint != null) endpoint.stop(0);
        if (registry != null) registry.close();
        if (logger != null) logger.detachAndStopAllAppenders();
    }
}
