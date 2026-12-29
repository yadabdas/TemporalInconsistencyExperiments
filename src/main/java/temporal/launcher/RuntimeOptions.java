/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal.launcher;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import temporal.config.Config;
import temporal.management.*;
import temporal.telemetry.Telemetry;
import temporal.telemetry.Trace;

import java.io.File;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

public final class RuntimeOptions implements AutoCloseable {
    private final Map<String,String> args = new HashMap<>();
    public final String instance, experiment, implementation;
    public final Telemetry telemetry;
    public final Control control;
    public volatile Supplier<String> statistics = () -> "";
    private final Management management;
    private final AtomicBoolean closed = new AtomicBoolean();

    public RuntimeOptions(String role, String[] arguments) throws Exception {
        for (String arg : arguments) {
            if (!arg.startsWith("--") || !arg.contains("=")) throw new IllegalArgumentException(arg);
            args.put(arg.substring(2, arg.indexOf('=')), arg.substring(arg.indexOf('=') + 1));
        }
        boolean server = role.equals("server");
        implementation = server ? "jetty" : option("implementation", "classic");
        instance = option("instance", role + "-" + UUID.randomUUID());
        if (!instance.matches("[a-zA-Z0-9_-]+")) throw new IllegalArgumentException("Invalid instance");
        experiment = option("experiment", UUID.randomUUID().toString());
        ObjectMapper mapper = new ObjectMapper()
                .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        ObjectNode tree = mapper.valueToTree(Config.defaults());
        if (args.containsKey("config"))
            mapper.readerForUpdating(tree).readValue(new File(args.get("config")));
        Config initial = mapper.treeToValue(tree, Config.class);
        telemetry = new Telemetry(initial.telemetry(), instance, role, implementation,
                new InetSocketAddress(option("metricsHost", "127.0.0.1"), number("metrics", server ? 9091 : 9092)));
        control = new Control(initial,
                () -> "completed=" + telemetry.completed.sum() + " " + statistics.get(),
                config -> telemetry.event(new Trace(experiment, null, null, config.version()),
                        "configuration", 0, "ok", config));
        management = new Management(number("jmx", server ? 9010 : 9020), control);
    }

    public int number(String key, int fallback) { return Integer.parseInt(option(key, "" + fallback)); }
    public String option(String key, String fallback) { return args.getOrDefault(key, fallback); }

    public void ready(int port, Runnable shutdown) {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { shutdown.run(); } finally { close(); }
        }));
        System.out.printf("READY %s %d %d %s %s%n", instance, port, telemetry.port(), management.url(), experiment);
    }

    public void close() {
        if (closed.compareAndSet(false, true)) {
            try { management.close(); }
            catch (Exception e) { e.printStackTrace(); }
            telemetry.close();
        }
    }
}
