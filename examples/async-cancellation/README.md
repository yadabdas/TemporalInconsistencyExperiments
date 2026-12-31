# Does cancelling ListTables free the only HTTP slot?

Run from the repository root with JDK 21. The Gradle wrapper downloads dependencies on the first run.

```sh
./gradlew -q -p examples/async-cancellation run
```

[CancelDemo.java](CancelDemo.java) starts a JDK HTTP server on loopback with a random port. It uses dummy credentials, one attempt, one CRT pool slot and an 800 ms acquisition timeout. No AWS account, VM, external service or separate server is needed.

Each trial uses a fresh async DynamoDB client. The server reads the first request and holds its response. The client then submits a second call on the same pool.

| First call | Observed with SDK 2.61.7 and CRT 0.50.1 |
|---|---|
| Cancel the public future after arrival | Cancellation returns true. The second call fails to acquire a connection. |
| Let the three-second SDK API deadline expire | The server receives the second call and it succeeds. |

Both trials release the held response and try a recovery call. Both recovery calls should succeed. The 15-second server limit is a cleanup safeguard. The example disables the socket-timeout preview so the comparison isolates cancellation. It reports actual outcomes, so a different result is visible if you change versions.

To report a difference, include the console output, JDK, OS and resolved CRT version. Check the latter with `./gradlew -q -p examples/async-cancellation dependencyInsight --dependency software.amazon.awssdk.crt:aws-crt --configuration runtimeClasspath`.
