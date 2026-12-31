# What happens when Jetty closes an idle connection between two calls?

Run from the repository root with JDK 21. The Gradle wrapper downloads dependencies on the first run.

```sh
./gradlew -q -p examples/idle-connection run
```

[IdlePair.java](IdlePair.java) runs an async DynamoDB client against Jetty on a random loopback port with dummy credentials. No AWS account, VM or separate server is needed. It uses AWS SDK for Java 2.61.7, CRT 0.50.1 and Jetty 12.0.33.

After warming up, the example tries 100 pairs of `ListTables` calls. Jetty’s idle timeout is 60 ms. The client waits 56–64 ms after the first call returns before starting the second. It uses one pool slot, an 800 ms acquisition timeout and one attempt per call.

## Reading the output

- A failed first call skips that pair. The denominator counts pairs that reached the second call.
- Each failed second call prints its request ID and the underlying exception. The final line lists which of those IDs Jetty saw.
- Results depend on scheduling. A run with zero failures is possible.

A connection-closed error alone cannot establish when the connection became ineligible for reuse. This example shows what the caller and server observed. Determining what the pool knew at assignment requires native tracing.
