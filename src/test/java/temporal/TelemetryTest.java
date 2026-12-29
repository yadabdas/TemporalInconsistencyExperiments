/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import temporal.telemetry.*;
import java.net.*;
import java.nio.file.*;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class TelemetryTest {
    @Test void recordsAndScrapes(@TempDir Path dir) throws Exception {
        var address = new InetSocketAddress("127.0.0.1", 0);
        var trace = new Trace("run", "uniqueRequest", "uniqueConnection", 3);
        for (boolean events : new boolean[]{true,false}) {
            for (boolean metrics : new boolean[]{true,false}) {
                String id = "test-" + events + metrics;
                var settings = new Telemetry.Settings(events, metrics, dir.toString(), Telemetry.Rotation.MINUTE);
                try (var t = new Telemetry(settings, id, "client", "classic", address)) {
                    t.event(trace, "callerComplete", System.nanoTime(), "ok", Map.of("size", 20));
                    t.bytes(20);
                    if (metrics) {
                        try (var input = URI.create("http://127.0.0.1:" + t.port() + "/metrics").toURL().openStream()) {
                            String body = new String(input.readAllBytes());
                            assertTrue(body.contains("experimental_elapsed_seconds_count"));
                            assertTrue(body.contains("experimental_body_bytes_bucket"));
                            assertTrue(body.contains("jvm_threads_live"));
                            assertFalse(body.contains("unique"));
                        }
                    } else assertEquals(-1, t.port());
                }
                assertEquals(events, Files.exists(dir.resolve(id)));
                if (events) try (var files = Files.list(dir.resolve(id))) {
                    var node = new ObjectMapper().readTree(files.findFirst().orElseThrow().toFile());
                    assertEquals(trace.requestId(), node.path("requestId").asText());
                    assertEquals(20, node.at("/attributes/size").asInt());
                }
            }
        }
    }
}
