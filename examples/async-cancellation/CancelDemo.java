/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.*;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.http.crt.AwsCrtAsyncHttpClient;
import software.amazon.awssdk.http.crt.ProxyConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbAsyncClient;

public class CancelDemo {
    public static void main(String[] args) throws Exception {
        runTrial(false);
        runTrial(true);
    }

    static void runTrial(boolean deadline) throws Exception {
        System.out.println(deadline ? "\nSDK deadline" : "\nPublic cancellation");
        var arrived = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setExecutor(workers); // Other requests can run while the first is held.
            server.createContext("/", exchange -> {
                try (exchange) {
                    exchange.getRequestBody().readAllBytes();
                    String id = exchange.getRequestHeaders().getFirst("X-Call");
                    System.out.println("Server received " + id);
                    if ("first".equals(id)) {
                        arrived.countDown();
                        if (!release.await(15, TimeUnit.SECONDS)) return;
                    }
                    byte[] body = "{\"TableNames\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/x-amz-json-1.0");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
            var http = AwsCrtAsyncHttpClient.builder()
                .proxyConfiguration(ProxyConfiguration.builder()
                    .useSystemPropertyValues(false).useEnvironmentVariableValues(false).build())
                .maxConcurrency(1).connectionAcquisitionTimeout(Duration.ofMillis(800));
            try (var client = DynamoDbAsyncClient.builder()
                    .endpointOverride(URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                    .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "dummy")))
                    .region(Region.US_EAST_1).httpClientBuilder(http)
                    .overrideConfiguration(c -> c.retryStrategy(r -> r.maxAttempts(1))).build()) {
                try {
                    var first = client.listTables(r -> r.overrideConfiguration(o -> {
                        o.putHeader("X-Call", "first");
                        if (deadline) o.apiCallTimeout(Duration.ofSeconds(3));
                    }));
                    if (!arrived.await(5, TimeUnit.SECONDS) || first.isDone())
                        throw new IllegalStateException("First call was not in flight. Retry the demo.");
                    if (deadline) {
                        try {
                            first.get(5, TimeUnit.SECONDS);
                            throw new IllegalStateException("Expected SDK timeout");
                        } catch (ExecutionException e) {
                            if (!(e.getCause() instanceof ApiCallTimeoutException)) throw e;
                            System.out.println("First call exceeded SDK deadline");
                        }
                    } else {
                        System.out.println("cancel(true) returned " + first.cancel(true));
                    }
                    try {
                        call(client, "second");
                    } catch (ExecutionException e) {
                        Throwable cause = e.getCause();
                        while (cause.getCause() != null) cause = cause.getCause();
                        System.out.println("second failed with " + cause);
                    }
                } finally {
                    release.countDown();
                }
                call(client, "recovery");
            } finally {
                server.stop(0);
            }
        }
    }

    static void call(DynamoDbAsyncClient client, String id) throws Exception {
        client.listTables(r -> r.overrideConfiguration(o -> o.putHeader("X-Call", id)))
              .get(5, TimeUnit.SECONDS);
        System.out.println(id + " succeeded");
    }
}
