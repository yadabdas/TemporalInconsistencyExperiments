/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.*;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class ServerTest {
    @Test void chunked(@TempDir Path root) throws Exception {
        var path = root.resolve("server.json");
        java.nio.file.Files.writeString(path, """
                {"app":{"status":202},"telemetry":{"rotation":"MINUTE"}}
                """);
        try (var server = new Child(root, "Server", "--config=" + path)) {
            server.update("http", "{\"requestIdleMs\":7500}");
            server.update("app", "{\"mode\":\"CHUNKED\",\"intervalMs\":5,\"payloadBytes\":300}");
            try (var in = URI.create("http://127.0.0.1:" + server.port).toURL().openStream()) {
                assertEquals(300, in.readAllBytes().length);
            }
            assertEquals("ok", server.await("requestComplete", 1).path("outcome").asText());
            assertEquals(30000, server.await("connectionOpened", 1).at("/attributes/idleMs").asInt());
            assertEquals(7500, server.await("requestArrival", 1).at("/attributes/effectiveIdleMs").asInt());
            assertEquals(3, server.events("writeComplete").size());
            assertEquals(202, server.await("responseStart", 1).at("/attributes/status").asInt());
        }
    }
}
