import java.net.URI;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.*;
import org.eclipse.jetty.util.Callback;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.http.crt.*;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.*;

public class IdlePair extends Handler.Abstract {
    static final Set<String> seen = ConcurrentHashMap.newKeySet();

    public boolean handle(Request req, Response res, Callback cb) throws Exception {
        Content.Source.asByteBuffer(req);
        String id = req.getHeaders().get("X-Call");
        seen.add(id);
        if ("warmup".equals(id)) res.getHeaders().put("Connection", "close");
        res.getHeaders().put("Content-Type", "application/x-amz-json-1.0");
        res.write(true, ByteBuffer.wrap("{\"TableNames\":[]}".getBytes()), cb);
        return true;
    }

    public static void main(String[] args) throws Exception {
        var server = new Server();
        var net = new ServerConnector(server);
        net.setHost("127.0.0.1");
        net.setPort(0);
        net.setIdleTimeout(5000);
        server.addConnector(net);
        server.setHandler(new IdlePair());
        server.start();
        var proxy = ProxyConfiguration.builder().useSystemPropertyValues(false)
            .useEnvironmentVariableValues(false).build();
        var http = AwsCrtAsyncHttpClient.builder().proxyConfiguration(proxy)
            .maxConcurrency(1).numEventLoopThreads(2)
            .connectionAcquisitionTimeout(Duration.ofMillis(800));
        try (var client = DynamoDbAsyncClient.builder()
                .endpointOverride(URI.create("http://127.0.0.1:" + net.getLocalPort()))
                .region(Region.US_EAST_1).httpClientBuilder(http)
                .credentialsProvider(StaticCredentialsProvider.create(
                    AwsBasicCredentials.create("local", "dummy")))
                .overrideConfiguration(c -> c.retryStrategy(r -> r.maxAttempts(1))).build()) {
            call(client, "warmup");
            net.setIdleTimeout(60);
            int pairs = 0;
            var failed = new ArrayList<String>();
            for (int i = 1; i <= 100; i++) {
                try {
                    call(client, "first-" + i);
                } catch (ExecutionException e) {
                    System.out.println("Skipping pair " + i + " after first call failed: " + e.getCause());
                    continue;
                }
                pairs++;
                Thread.sleep(56 + i % 9);
                String id = "second-" + i;
                try {
                    call(client, id);
                } catch (ExecutionException e) {
                    Throwable t = e.getCause();
                    while (t.getCause() != null) t = t.getCause();
                    System.out.println(id + " " + t);
                    failed.add(id);
                }
                Thread.sleep(4);
            }
            System.out.println("Second calls that failed: " + failed.size() + "/" + pairs);
            System.out.println("Of those, Jetty saw: " + failed.stream().filter(seen::contains).toList());
        } finally {
            server.stop();
        }
    }

    static void call(DynamoDbAsyncClient client, String id) throws Exception {
        client.listTables(r -> r.overrideConfiguration(o -> o.putHeader("X-Call", id)))
              .get(5, TimeUnit.SECONDS);
    }
}
