/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import temporal.management.ControlMBean;

import javax.management.*;
import javax.management.remote.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

import java.util.stream.Stream;

final class Child implements AutoCloseable {
    private final Process process;
    private final Path dir, log;
    private final ObjectMapper mapper = new ObjectMapper();
    private JMXConnector jmx;
    ControlMBean control;
    int port, metrics;

    Child(Path root, String role, String... args) throws Exception {
        dir = root.resolve(role);
        log = root.resolve(role + ".log");
        List<String> command = new ArrayList<>(List.of(System.getProperty("java.home") + "/bin/java",
                "-cp", System.getProperty("experiment.classpath"), "temporal.launcher." + role + "Main",
                "--instance=" + role, "--jmx=0", "--metrics=0", "--port=0"));
        command.addAll(List.of(args));
        process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        try {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (process.isAlive() && System.nanoTime() < until) {
                for (String line : Files.readAllLines(log)) {
                    if (!line.startsWith("READY ")) continue;
                    String[] parts = line.split(" ");
                    if (parts.length < 6) continue;
                    port = Integer.parseInt(parts[2]);
                    metrics = Integer.parseInt(parts[3]);
                    jmx = JMXConnectorFactory.connect(new JMXServiceURL(parts[4]));
                    control = JMX.newMBeanProxy(jmx.getMBeanServerConnection(),
                            new ObjectName("temporal:type=Control"), ControlMBean.class);
                    return;
                }
                Thread.sleep(50);
            }
            throw new AssertionError(Files.readString(log));
        } catch (Throwable t) {
            close();
            throw t;
        }
    }

    void update(String section, String patch) throws Exception {
        ObjectNode tree = (ObjectNode) mapper.readTree(control.getConfiguration());
        ((ObjectNode) tree.get(section)).setAll((ObjectNode) mapper.readTree(patch));
        tree.put("version", control.getVersion() + 1);
        control.replace(tree.toString());
    }

    List<JsonNode> events(String type) throws Exception {
        List<JsonNode> result = new ArrayList<>();
        try (Stream<Path> paths = Files.list(dir.getParent().resolve("events").resolve(dir.getFileName()))) {
            for (Path path : paths.sorted().toList()) {
                String content = Files.readString(path);
                for (String line : content.substring(0, content.lastIndexOf('\n') + 1).lines().toList()) {
                    var event = mapper.readTree(line);
                    if (event.path("type").asText().equals(type)) result.add(event);
                }
            }
        }
        return result;
    }

    JsonNode await(String type, int count) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < until && process.isAlive()) {
            var list = events(type);
            if (list.size() >= count) return list.get(count - 1);
            Thread.sleep(30);
        }
        throw new AssertionError(type + " " + count + " " + Files.readString(log) + events("callerComplete"));
    }

    String scrape() throws Exception {
        try (var input = java.net.URI.create("http://127.0.0.1:" + metrics + "/metrics").toURL().openStream()) {
            return new String(input.readAllBytes());
        }
    }

    void request() throws Exception {
        process.getOutputStream().write('\n');
        process.getOutputStream().flush();
    }

    public void close() throws Exception {
        try { if (jmx != null) jmx.close(); }
        finally {
            process.destroy();
            if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly().waitFor();
        }
    }
}
