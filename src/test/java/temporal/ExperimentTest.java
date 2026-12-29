/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class ExperimentTest {
    @TempDir Path root;

    private Child client(Child server, String implementation) throws Exception {
        return new Child(root, "Client", "--count=0", "--implementation=" + implementation,
                "--url=http://127.0.0.1:" + server.port + "/");
    }

    @ParameterizedTest @ValueSource(strings = {"classic", "async"})
    void lifecycles(String implementation) throws Exception {
        try (var server = new Child(root, "Server"); var client = client(server, implementation)) {
            client.request();
            var first = client.await("callerComplete", 1);
            assertEquals("ok", first.path("outcome").asText(), first.toString());
            var arrival = server.await("requestArrival", 1);
            assertEquals(first.get("requestId"), arrival.get("requestId"));
            assertEquals(first.get("experimentId"), arrival.get("experimentId"));
            assertTrue(first.path("connectionId").isTextual());
            assertEquals(1024, client.await("bodyComplete", 1).at("/attributes/bytes").asInt());
            client.await("connectionReleased", 1);
            assertTrue(client.scrape().contains("pool_available"));
            assertTrue(server.scrape().contains("jetty_threads_busy"));

            server.update("tcp", "{\"keepAlive\":true}");
            server.update("http", "{\"connectionIdleMs\":400}");
            server.update("app", "{\"mode\":\"DELAYED\",\"responseMs\":200,\"closeAfterResponse\":true}");
            client.update("tcp", "{\"noDelay\":false}");
            client.request();
            var second = client.await("callerComplete", 2);
            assertEquals("ok", second.path("outcome").asText());
            assertEquals(first.get("connectionId"), client.await("connectionReused", 1).get("connectionId"));
            assertEquals(1, server.await("requestArrival", 2).at("/attributes/connectionVersion").asInt());
            assertTrue(server.await("processingComplete", 2).path("durationNanos").asLong() >= 150_000_000);
            client.await("connectionClosed", 1);

            server.update("app", "{\"mode\":\"IMMEDIATE\",\"closeAfterResponse\":false}");
            client.request();
            assertEquals("ok", client.await("callerComplete", 3).path("outcome").asText());
            var opened = server.await("connectionOpened", 2);
            assertEquals(5, opened.path("version").asInt());
            assertTrue(opened.at("/attributes/effective/SO_KEEPALIVE").asBoolean());
            var next = client.await("connectionOpened", 2);
            assertEquals(2, next.path("version").asInt());
            assertFalse(next.at("/attributes/effective/TCP_NODELAY").asBoolean(true));
            assertEquals(2, client.await("configuration", 2).at("/attributes/version").asInt());
            assertEquals(opened.get("connectionId"), server.await("connectionClosed", 2).get("connectionId"));

            server.update("http", "{\"connectionIdleMs\":30000}");
            client.update("pool", "{\"evictIdleMs\":250}");
            client.await("connectionClosed", 2);
            client.request();
            assertEquals("ok", client.await("callerComplete", 4).path("outcome").asText());
            var last = client.await("connectionOpened", 3);
            assertEquals(last.get("connectionId"), client.await("connectionClosed", 3).get("connectionId"));
        }
    }

    @org.junit.jupiter.api.Test void asyncSelectIntervalFromFile() throws Exception {
        var config = java.nio.file.Files.writeString(root.resolve("async.json"), """
                {"reactor":{"selectIntervalMs":50},"http":{"responseMs":300}}
                """);
        try (var server = new Child(root, "Server");
             var client = new Child(root, "Client", "--count=0", "--implementation=async",
                     "--config=" + config, "--url=http://127.0.0.1:" + server.port + "/")) {
            server.update("app", "{\"mode\":\"DELAYED\",\"responseMs\":1500}");
            client.request();
            var initial = client.await("configuration", 1);
            assertEquals(50, initial.at("/attributes/reactor/selectIntervalMs").asInt());
            assertEquals(300, initial.at("/attributes/http/responseMs").asInt());
            var assigned = client.await("connectionAssigned", 1);
            var timeout = client.await("sessionTimeout", 1);
            assertEquals(assigned.get("connectionId"), timeout.get("connectionId"));
            assertEquals("timeout", client.await("callerComplete", 1).path("outcome").asText());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"classic", "async"})
    void timeouts(String implementation) throws Exception {
        try (var server = new Child(root, "Server"); var client = client(server, implementation)) {
            client.update("pool", "{\"maxTotal\":1,\"maxPerRoute\":1,\"acquireMs\":150}");
            server.update("app", "{\"mode\":\"HEADERS\",\"responseMs\":1200}");
            client.request();
            server.await("requestArrival", 1);
            client.request();
            client.await("callerComplete", 2);
            var outcomes = client.events("callerComplete").stream().map(n -> n.path("outcome").asText()).sorted().toList();
            assertEquals(java.util.List.of("ok", "timeout"), outcomes, client.events("callerComplete").toString());
            client.await("acquisitionFailed", 1);

            client.update("http", "{\"responseMs\":200}");
            client.request();
            assertEquals("timeout", client.await("callerComplete", 3).path("outcome").asText());
            server.update("app", "{\"mode\":\"PARTIAL\"}");
            client.request();
            client.await("responseHeaders", 2);
            assertEquals("timeout", client.await("callerComplete", 4).path("outcome").asText());
            assertEquals(1, client.events("bodyComplete").size());
            client.update("app", "{\"deadlineMs\":75}");
            client.request();
            client.await("cancellationStart", 1);
            assertEquals("timeout", client.await("callerComplete", 5).path("outcome").asText());
            server.update("app", "{\"mode\":\"ABORT\"}");
            client.update("app", "{\"deadlineMs\":0}");
            client.request();
            assertEquals("error", client.await("callerComplete", 6).path("outcome").asText());
        }
    }
}
