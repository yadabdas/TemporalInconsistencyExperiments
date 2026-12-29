# Temporal Configuration Inconsistency (Part 2): What Exactly Timed Out?

*Suggested pre-read — [Temporal Configuration Inconsistency: From Inefficiency to Vulnerabilities](https://sycure.wordpress.com/2026/12/09/temporal-configuration-inconsistency-from-inefficiency-to-vulnerabilities/)*

**AI assistance** — The idea and direction were my own. I used OpenAI’s ChatGPT and Codex to help write the test code, set up and run the experiments, analyze the results, and draft and edit this article.

## Introduction

_**In distributed systems, timing out is easy. Getting the underlying work to stop when the caller stops waiting is the hard part.**_

In my previous article, I described a request with a five-second deadline and a thirty-second socket read timeout. If both timers started together and cancellation failed to interrupt the blocking read, the connection could remain occupied for another twenty-five seconds after the caller timed out.

I tested how Apache HttpClient handles timeouts and cancellation. In one Async test, the caller timed out after about 1.5 seconds. The pool’s only slot stayed occupied for another 4.5 seconds.

**When we say a request has timed out, what exactly has stopped waiting, and what is still tied up?**

Let’s follow two HTTP/1.1 requests over a single TCP connection. The first request leases a slot from the pool. If that slot has no usable connection, the client opens one. The acquisition timeout governs the wait for a slot. The connection timeout governs the next step, establishing the TCP connection.

The client sends the request and waits for a response. Once it has read the response body, it can return the connection to the pool. If the connection is still open and usable when the second request leases it, the client skips connection establishment.

What happens if the caller’s deadline expires while the client is still waiting for a response? That’s where I started measuring how long the pool slot stayed occupied.

![Two HTTP requests sharing one TCP connection, with separate time windows for connection establishment, pool leases, socket reads and request deadlines](tcp_lifeline_window.jpeg)

*Figure 1. Simplified for clarity. Appendix 1 defines the timeout settings. Appendix 2 explains the assumptions and omissions.*

You can find the code, setup instructions and measured results in [TemporalInconsistencyExperiments on GitHub](https://github.com/yadabdas/TemporalInconsistencyExperiments). The [reproduction guide](#reproducing-the-experiments) links each experiment to its source files and results.

## 1. Which timeout controls the read?

Java’s [`SO_TIMEOUT`][socket] limits how long a single blocking read can wait for data. A response can take a minute to arrive in full without triggering a five-second timeout if each read returns within five seconds. When a read does time out, Java throws `SocketTimeoutException`. The socket remains valid, and the HTTP client decides whether to close it.

In Apache HttpClient 5.5.2, both [Classic][classic] and [Async][async] call `endpoint.setSocketTimeout(responseTimeout)` when the request specifies a response timeout. **The response timeout overrides the socket default for that exchange.**

Classic calls [Java’s `Socket.setSoTimeout()`][classic-io]. Async sets a timeout on the [I/O session][async-io], which the [reactor checks periodically][reactor].

### Experimental setup

I configured Jetty to delay its response for 2,600 ms, exceeding both the client-side response timeout and socket read timeout. This allowed me to measure how long connections remained leased before timing out and how that affected queued requests waiting for pool capacity. See Appendix 3 for the full setup.

### Experimental results

| Socket default (ms) | Response timeout (ms) | Classic lease (ms) | Async lease (ms) | Classic acquisition failure (ms) | Async acquisition failure (ms) | Acquisition failures |
|---:|---:|---:|---:|---:|---:|---:|
| 500 | 500 | 524.8 | 515.7 | — | — | 0/32 |
| 2,000 | 500 | 524.4 | 515.5 | — | — | 0/32 |
| 2,000 | Unset | 2,012.2 | 2,028.6 | 804.0 | **1,907.4** | 32/32 |

*Table 1. For the first four requests in each batch, I measured lease duration from successful acquisition to release. For queued requests that failed, I measured from `acquisitionStart` to `acquisitionFailed`. Times are medians across both idle limits. The last column counts queued failures across both clients.*

Quadrupling the socket default barely changed lease duration while the 500 ms response timeout was in effect. Removing that override left the socket read timeout in control. All four slots stayed busy for about two seconds.

In that configuration, all 32 queued requests failed before reaching Jetty. The pool’s acquisition timeout was 800 ms, yet Classic reported failure after a median **804 ms** and Async after **1,907 ms**. None of those requests acquired a connection, so `SO_TIMEOUT` never applied to them.

Reducing the pool’s idle limit from 3,000 ms to 200 ms had little effect on these leases. Idle eviction applies only to unused connections.

### 1.1 Response timeout vs. application deadline

I then used a one-slot pool, a six-second socket timeout and a reused HTTP/1.1 connection. After Jetty received the request, I dropped packets in both directions. I restored traffic at least 2.2 seconds after the round began and immediately issued a follow-up request.

I tested two ways to enforce a 1.5-second limit. In the first, Apache enforced a response timeout. In the second, my application measured the deadline from the moment a worker created the HTTP exchange, before pool acquisition. Time spent waiting for a worker was outside that budget.

When the deadline expired, the application completed the caller’s result with a timeout and requested cancellation. For Async, it called `cancel(true)` on the future returned by Apache.

| Apache client | Limit | Caller (ms) | Pool release (ms) | Follow-ups succeeded |
|---|---|---:|---:|---:|
| Classic | Response timeout | 1,515 | 1,514 | 30/30 |
| Classic | Application deadline | 1,502 | 1,502 | 30/30 |
| Async | Response timeout | 1,523 | 1,522 | 30/30 |
| Async | Application deadline | 1,502 | 3,726 | 0/30 |

*Table 2. Median elapsed time from the client’s `requestStart` event during brief packet loss. Each row covers 30 requests across shared outages.*

All four groups reported a timeout near 1.5 seconds. In the Async deadline group, the original request still held the slot when I restored traffic. **None of the 30 follow-ups reached Jetty.**

In the first Async deadline trial with TCP keepalive and linger disabled, the caller completed at 1,513.8 ms. The follow-up started at 2,355.1 ms. The original request received HTTP 200 headers at 3,750.9 ms. Apache reported the follow-up’s acquisition failure at 3,751.5 ms and released the original lease at 3,752.2 ms.

#### What changed in Apache HttpClient 5.7?

I repeated the experiment with Async 5.5.2 and 5.7 sharing the same outages (Appendix 5). Both versions reported a timeout to the caller after about 1.5 seconds, and every call to `cancel(true)` returned `true`. On 5.5.2, the slot stayed occupied for a median **2,225.50 ms after caller completion**. On 5.7, the pool typically freed the slot just before the client recorded caller completion.

| Apache Async | Limit | Caller (ms) | Pool release (ms) | Follow-ups succeeded |
|---|---|---:|---:|---:|
| 5.5.2, Table 2 | Application deadline | 1,502 | 3,726 | 0/30 |
| 5.5.2, paired | Application deadline | 1,503 | 3,728 | 0/30 |
| 5.7, paired | Application deadline | 1,502 | 1,502 | 30/30 |

On 5.5.2 a completed pool acquisition could overwrite the active HTTP exchange’s cancellation handler. Version 5.7 isolates the acquisition handler, so cancellation could reach the active exchange on these reused connections. All 30 paired follow-ups succeeded on 5.7. None succeeded on 5.5.2.

### 1.2 When packet loss outlasts the read timeout

I repeated the Async deadline test with fresh and reused connections and kept dropping packets beyond six seconds. On reused 5.5.2 connections with TCP keepalive off, median caller completion was 1,503 ms and median release was 6,034 ms across three trials. With keepalive enabled (one second idle, one second between probes, three probes), median release fell to 4,125 ms. The caller still timed out near 1.5 seconds.

In that baseline, the pool freed the slot within 100 ms of caller completion in five of six fresh trials and none of six reused trials. In a separate paired run, 5.7 released all six reused connections promptly, but only three of six fresh connections.

A larger test exposed a second race in 5.7. The reactor could register the HTTP exchange’s cancellation handler before the initiating thread finished registering the connect handler. The late registration replaced the active handler. When I called `cancel(true)`, the outer future returned `true` while the HTTP exchange continued.

I reproduced the race on Linux without dropping packets. The slot was still leased after 100 ms in **99 of 2,000 stock requests** and **95 of 2,000 traced requests**. All 95 traced misses targeted the completed connect future. I reported the race in [Apache HttpClient issue #3363](https://github.com/apache/httpcomponents-client/issues/3363). Appendix 6 shows the registration order and the diagnostic change I tested.


## Conclusion

**Could the next request run?** In the brief Apache Async 5.5.2 outage, both limits timed out the caller in about 1.5 seconds. With a response timeout, all 30 follow-ups succeeded. With the application deadline alone, all 30 failed.

On reused connections, switching to 5.7 changed the paired deadline result from 0/30 successful follow-ups to 30/30. Fresh connections exposed a separate cancellation race that I could reproduce even without packet loss.

What started as an investigation into timeout configuration turned into an investigation of cancellation propagation and resource management. The same configuration produced different outcomes depending on the client implementation, library version, connection reuse and even the order in which threads executed.

This is the same structural failure mode I wrote about in [Temporal Configuration Inconsistency: From Inefficiency to Vulnerabilities](https://sycure.wordpress.com/2026/12/09/temporal-configuration-inconsistency-from-inefficiency-to-vulnerabilities/), just seen from the socket and pool side.

`SO_TIMEOUT` watches for a stalled read. A deadline limits how long the caller should wait. Whether the underlying operation stops when that deadline expires depends on how cancellation propagates through the implementation. That’s why I measure when the pool releases the slot separately from when the caller times out.

I plan to run the same tests against popular SDK clients, including the AWS SDK (both Apache-based and CRT-based), to see how their timeout and cancellation layers interact with the underlying HTTP client.

### Reproducing the experiments

Start with the [setup instructions](../README.md#run-locally). From the project root, run [`./run.sh`](../run.sh) to build the clients, run the experiments and regenerate the [results report](results.md). The [report generator](../experiments/report.py) can also rebuild the tables from existing local event logs.

The full suite uses Intel macOS, Apple Virtualization, Java 21 and Python 3.11 or later. On the first run, [the setup script](../setup-vm.sh) downloads and verifies the Alpine packages, builds the guest and tests it. The [guest launcher](../experiments/guest.sh) keeps packet filtering inside the isolated VM.

| Experiment | Java driver | Analysis | Measured results |
|---|---|---|---|
| Table 1 · Delayed response and idle eviction | [Read sweep](../experiments/read/ReadSweep.java) | [Lease and queue timings](../experiments/read/analyze.py) | [Classic vs. Async](results.md#1-delayed-jetty-response--table-1-and-appendix-3) |
| Table 2 · Brief packet loss | [Response timeout vs. deadline](../experiments/short-read-linux/Run.java) | [Recovery](../experiments/short-read-linux/analyze.py) | [Caller, release and follow-ups](results.md#2-brief-outage--table-2-and-appendix-4) |
| Appendix 5 · Shared outages | [Paired versions](../experiments/paired/Run.java) | [Event correlation](../experiments/paired/analyze.py) | [Version comparison](results.md#3-shared-brief-outages--appendix-5), [timing by layer](results.md#4-application-deadline-by-layer), [socket settings](results.md#5-socket-settings-during-the-paired-deadline-test) |
| Appendix 5 · Reused connections | [Cancellation probe](../experiments/cancellation/Probe.java) | [Instrumentation](../experiments/cancellation/Weave.java) and [runner](../experiments/probe.sh) | [Acquisition cancellation](results.md#10-separate-acquisition-cancellation-probe--appendix-5) |
| Appendix 6 · Sustained packet loss | [5.5.2 baseline](../experiments/short-read-paired/Run.java) and [paired versions](../experiments/sustained-pair/Run.java) | [Baseline](../experiments/short-read-paired/analyze.py) and [paired analysis](../experiments/sustained-pair/analyze.py) | [Fresh vs. reused](results.md#6-sustained-loss--appendix-6) |
| Appendix 6 · Fresh-connection race | [Race driver](../experiments/race/Run.java) and [diagnostic changes](../experiments/race/Weave.java) | [Trace analysis](../experiments/race/analyze.py) | [All four modes](results.md#7-fresh-57-connections-under-sustained-loss) and [individual late releases](results.md#8-individual-late-releases-without-an-injected-pause) |
| Appendix 6 · Held responses without packet loss | [Linux](../experiments/held/Fast.java) and [macOS](../experiments/held/mac/Fast.java) | [Lease checks](../experiments/held/checkfast.py) | [Held-response trials](results.md#9-held-responses-without-packet-loss) |

The shared [Classic client](../src/main/java/temporal/client/apache/Classic.java), [Async client](../src/main/java/temporal/client/apache/Async.java) and [Jetty server](../src/main/java/temporal/server/jetty/ExperimentServer.java) show where each timeout or delay takes effect. The standalone probes call Apache directly. Race frequency varies with scheduling, so compare the cancellation target and lease lifetime as well as the counts.

## Appendix 1 — Timeout settings and related controls

| Setting | What it governs |
|---|---|
| Connection acquisition timeout | The configured time budget for acquiring a pool slot. The client may report expiration later, depending on its implementation. |
| Connection timeout | How long the client may spend establishing a new connection. A pooled connection can serve many requests after this timer ends. |
| Socket read timeout (`SO_TIMEOUT`) | How long an individual blocking socket read may wait for data. |
| Apache response timeout | The timeout applied to the endpoint for the exchange in the tested HTTP/1.1 paths. Pool acquisition happens earlier. |
| Request deadline | The time budget for the operation, measured from its defined start. |
| `apiCallAttemptTimeout` | The SDK’s budget for one attempt. Each retry gets its own attempt budget, subject to the overall deadline. |
| `apiCallTimeout` | The SDK’s budget for the entire operation, including retries and backoff. |
| CRT inactivity timeout | How long an active connection can go without sufficient transfer progress. |
| [TCP keepalive][tcp] | Probes an idle TCP peer. The peer can acknowledge probes while its application is still processing a request. |
| Pool idle timeout | How long an unused connection may sit in the pool before it becomes eligible for eviction. |
| Connection time to live (TTL) | How long a client allows a connection to remain eligible for reuse. Enforcement depends on the pool. |
| `SO_LINGER` | Controls close behavior when outbound data remains queued. A positive interval can delay the return of `close()`. |

## Appendix 2 — Diagram assumptions and omissions

The diagram assumes two sequential HTTP/1.1 requests. The client keeps the connection in the pool, and neither the server nor a middlebox closes it between requests.

For clarity, the diagram omits the following details.

- HTTP/2 and HTTP/3 multiplexing and concurrent streams
- Server-initiated connection closures, idle timeouts and limits on requests per connection
- TCP window scaling, selective acknowledgements (SACK), timestamps, Nagle’s algorithm, delayed ACKs and retransmissions
- TLS 1.3 early data (0-RTT), session resumption and certificate validation
- Connection pool eviction policies and validation when borrowing a connection
- Overlap between sending a request and receiving a response, and the precise timing of TCP state transitions

[socket]: https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/net/Socket.html#setSoTimeout(int)
[classic]: https://github.com/apache/httpcomponents-client/blob/rel/v5.5.2/httpclient5/src/main/java/org/apache/hc/client5/http/impl/classic/InternalExecRuntime.java#L225-L229
[async]: https://github.com/apache/httpcomponents-client/blob/rel/v5.5.2/httpclient5/src/main/java/org/apache/hc/client5/http/impl/async/InternalHttpAsyncExecRuntime.java#L293-L298
[classic-io]: https://github.com/apache/httpcomponents-core/blob/rel/v5.3.6/httpcore5/src/main/java/org/apache/hc/core5/http/impl/io/BHttpConnectionBase.java#L207-L217
[async-io]: https://github.com/apache/httpcomponents-core/blob/rel/v5.3.6/httpcore5/src/main/java/org/apache/hc/core5/reactor/IOSessionImpl.java#L194-L224
[reactor]: https://github.com/apache/httpcomponents-core/blob/rel/v5.3.6/httpcore5/src/main/java/org/apache/hc/core5/reactor/SingleCoreIOReactor.java#L161-L169
[deadline]: https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/timeouts.html
[precision]: https://docs.aws.amazon.com/java/api/latest/software/amazon/awssdk/core/client/config/ClientOverrideConfiguration.html#apiCallTimeout()
[aws-so]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/http-clients/apache5-client/src/main/java/software/amazon/awssdk/http/apache5/Apache5HttpClient.java#L902-L908
[aws-conn]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/http-clients/apache5-client/src/main/java/software/amazon/awssdk/http/apache5/Apache5HttpClient.java#L817-L823
[aws-response]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/http-clients/apache5-client/src/main/java/software/amazon/awssdk/http/apache5/internal/impl/Apache5HttpRequestFactory.java#L91-L97
[sdk-default]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/http-client-spi/src/main/java/software/amazon/awssdk/http/SdkHttpConfigurationOption.java#L154-L178
[v1]: https://docs.aws.amazon.com/AWSJavaSDK/latest/javadoc/constant-values.html#com.amazonaws.ClientConfiguration.DEFAULT_SOCKET_TIMEOUT
[trackers]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/core/sdk-core/src/main/java/software/amazon/awssdk/core/internal/http/pipeline/stages/MakeHttpRequestStage.java#L82-L93
[sync-task]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/core/sdk-core/src/main/java/software/amazon/awssdk/core/internal/http/timers/SyncTimeoutTask.java#L53-L66
[aws-abort]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/http-clients/apache5-client/src/main/java/software/amazon/awssdk/http/apache5/Apache5HttpClient.java#L264-L280
[crt-sync]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/http-clients/aws-crt-client/src/main/java/software/amazon/awssdk/http/crt/AwsCrtHttpClient.java#L42-L46
[rollout]: https://aws.amazon.com/blogs/developer/announcing-default-socket-timeouts-for-aws-sdks-and-tools/
[crt-ownership]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/http-clients/aws-crt-client/src/main/java/software/amazon/awssdk/http/crt/AwsCrtHttpClient.java#L235-L249
[tier]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/core/aws-core/src/main/java/software/amazon/awssdk/awscore/client/builder/AwsDefaultClientBuilder.java#L273-L307
[monitor]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/http-clients/aws-crt-client/src/main/java/software/amazon/awssdk/http/crt/internal/AwsCrtConfigurationUtils.java#L56-L82
[crt-abort]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/http-clients/aws-crt-client/src/main/java/software/amazon/awssdk/http/crt/AwsCrtHttpClient.java#L153-L158
[async-stage]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/core/sdk-core/src/main/java/software/amazon/awssdk/core/internal/http/pipeline/stages/MakeAsyncHttpRequestStage.java#L226-L239
[crt-s-fail]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/http-clients/aws-crt-client/src/main/java/software/amazon/awssdk/http/crt/internal/CrtRequestExecutor.java#L75-L90
[crt-a-fail]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/http-clients/aws-crt-client/src/main/java/software/amazon/awssdk/http/crt/internal/CrtAsyncRequestExecutor.java#L82-L96
[cleanup]: https://github.com/aws/aws-sdk-java-v2/blob/2.61.7/http-clients/aws-crt-client/src/main/java/software/amazon/awssdk/http/crt/internal/response/ResponseHandlerHelper.java#L98-L119
[stream]: https://github.com/awslabs/aws-crt-java/blob/v0.50.1/src/main/java/software/amazon/awssdk/crt/http/HttpStreamBase.java#L115-L133
[classic-cancel]: https://github.com/apache/httpcomponents-client/blob/rel/v5.5.2/httpclient5/src/main/java/org/apache/hc/client5/http/classic/methods/HttpUriRequestBase.java#L58-L70
[async-future]: https://github.com/apache/httpcomponents-client/blob/rel/v5.5.2/httpclient5/src/main/java/org/apache/hc/client5/http/impl/async/CloseableHttpAsyncClient.java#L118-L130
[hard-cancel]: https://github.com/apache/httpcomponents-client/blob/rel/v5.5.2/httpclient5/src/main/java/org/apache/hc/client5/http/config/RequestConfig.java#L591-L622
[linger]: https://man7.org/linux/man-pages/man7/socket.7.html
[tcp]: https://www.rfc-editor.org/rfc/rfc9293.html#section-3.8.4

## Appendix 3 - Experimental setup (Which timeout controls the read?)

| Parameter | Configuration |
|---|---|
| HTTP server | Jetty 12.0.33 |
| HTTP clients | Apache HttpClient 5.5.2 Classic and Async |
| Server-side processing delay | 2,600 ms before sending response headers or body |
| Observed server-side completion | Median 2,607.6 ms from Jetty arrival across 256 measured requests that reached the server |
| Connection pool capacity | 4 per client |
| Initial concurrent requests | 4 per client, exhausting pool capacity |
| Additional queued requests | 2 per client, submitted 120 ms later |
| Connection acquisition timeout | 800 ms |
| Socket read timeout (`SO_TIMEOUT`) | 500 ms and 2,000 ms |
| HTTP response timeout | 500 ms or unset |
| Maximum connection idle time | 200 ms and 3,000 ms |
| Async reactor selector interval | 50 ms |
| Application-level deadline | Disabled |
| Automatic retries | Disabled |
| Repetitions | 1 warm-up and 4 measured batches per configuration |

* Lease duration measures the elapsed time between successful connection acquisition and connection release. It includes the time spent waiting for the server response. The client records `acquisitionStart` just before asking the pool for a slot. I did not measure the exact instant the pool enqueued the request. Classic records `acquisitionFailed` when the lease attempt throws an exception. Async records it in the failure callback.

## Appendix 4 - Experimental setup

I simulated temporary network packet loss to investigate whether a 1.5-second HTTP response timeout and an equivalent application-level deadline released connection pool resources at the same time when the socket read timeout was configured at six seconds.
I issued a follow-up request immediately after restoring network connectivity to measure resource availability.

| Parameter | Configuration |
|---|---|
| HTTP server | Jetty 12.0.33 |
| HTTP clients | Apache HttpClient 5.5.2 Classic and Async |
| HTTP protocol | HTTP/1.1 |
| Connection state | Previously established and reused |
| Server-side response delay | 600 ms before sending response headers or body |
| Connection pool capacity | 1 per client |
| Connection acquisition timeout | 800 ms |
| Socket read timeout (`SO_TIMEOUT`) | 6,000 ms |
| HTTP response timeout | 1,500 ms or unset |
| Application deadline | 1,500 ms or disabled |
| Cancellation mechanism | Classic `request.cancel()` and Async `future.cancel(true)` |
| Hard cancellation | Enabled |
| TCP keepalive | Enabled and disabled |
| TCP keepalive idle / interval / probe count | 1 s / 1 s / 3 |
| HTTP keep-alive duration | 15,000 ms |
| `SO_LINGER` | Disabled, 0 s and 2 s |
| Maximum connection idle time | 4,000 ms |
| Async reactor selector interval | 50 ms |
| Automatic retries | Disabled |
| Network failure simulation | Bidirectional TCP packet drops after Jetty received the requests |
| Traffic restoration | At least 2,200 ms after the round began, once all initial callers had finished |
| Observed packet-loss duration | 2,144–2,319 ms |
| Recovery test | One follow-up request per client immediately after traffic restoration |
| Repetitions | 5 measured rounds per configuration following connection warm-up |
| Total measured requests | 120 initial requests and 120 follow-up requests |
| Execution environment | Isolated Alpine Linux VM, Java 21 |



## Appendix 5 — What happens after an Apache Async application deadline?

I repeated the application-deadline test from Appendix 4 with Apache HttpClient Async 5.5.2 and 5.7 sharing the same network outages. **Both versions reported a timeout after about 1.5 seconds. Only 5.7 consistently freed the pool’s single slot before traffic returned.**

### 1. Caller timeout, pool release and recovery

| Async client | Caller completed (ms) | Pool released (ms) | Slot still leased at restoration | Follow-ups succeeded |
|---|---:|---:|---:|---:|
| 5.5.2, Table 2 | 1,502 | 3,726 | 30/30 | 0/30 |
| 5.5.2, paired | 1,503 | 3,728 | 30/30 | 0/30 |
| 5.7, paired | 1,502 | 1,502 | 0/30 | 30/30 |

*Times are medians from the initial request’s start. The first row reproduces the Async application-deadline result in Table 2. Only the last two rows shared outages.*

I paired requests by outage, TCP keepalive setting and `SO_LINGER` setting. Across those 30 pairs, **5.7 released the slot a median 2,226.15 ms earlier**. I calculated the difference within each pair before taking the median.

**How I ran the comparison.** Each client reused an established HTTP/1.1 connection. Jetty 12.0.33 delayed its response by 600 ms. Once all eight requests had reached Jetty, I waited 80 ms and dropped TCP packets in both directions. I restored traffic at least 2,200 ms after the round started, once all initial callers had finished. The median packet-loss interval was 2,206 ms. I immediately submitted one follow-up request per client.

| Setting | Paired rerun |
|---|---|
| Client and core libraries | HttpClient 5.5.2 with HttpCore 5.3.6 and HttpClient 5.7 with HttpCore 5.5.1 |
| Application deadline | 1,500 ms from exchange creation, with hard cancellation enabled |
| Socket read timeout and HTTP response timeout | 6,000 ms socket setting, response override unset |
| Pool capacity and acquisition timeout | One slot per client, 800 ms acquisition timeout |
| Maximum idle time and HTTP keep-alive | 4,000 ms and 15,000 ms, respectively |
| Async selector interval and retries | 50 ms, automatic retries disabled |
| Environment | Separate client JVMs in one four-vCPU Alpine Linux VM running Java 21.0.11 |

The rerun used eight Async clients per outage. Four tested the application deadline, covering both versions with TCP keepalive on and off. Four controls used a 1,500 ms HTTP response timeout with the application deadline disabled. Each version completed all 30 control follow-ups successfully. Median control release times were 1,523 ms on 5.5.2 and 1,522 ms on 5.7.

Across 15 shared outages, I measured 120 initial requests and 120 follow-ups, excluding warm-ups. Half of those requests belonged to the deadline comparison. Observations from the same outage may be correlated.

### 2. Initial request timing by layer

The clock starts at the client’s `requestStart` event. Each column contains medians for 30 application-deadline requests. A dash means the event was absent in the indicated observation window.

| Layer | Event | 5.5.2 (ms) | 5.7 (ms) |
|---|---|---:|---:|
| Pool | Acquisition completed | 2.29 | 1.57 |
| HTTP client | Connection reuse recorded | 6.37 | 5.25 |
| Jetty | Request arrived | 9.05 | 7.93 |
| Network | Packet drops began in both directions | 111.46 | 108.37 |
| Jetty | Response started | 612.14 | 611.60 |
| Jetty | Local write completed | 612.56 | 612.18 |
| Application | Deadline expired | 1,500.52 | 1,500.36 |
| Application | Cancellation initiated | 1,501.03 | 1,500.97 |
| Apache | Entered `future.cancel(true)` | 1,501.71 | 1,501.56 |
| Apache | Returned from `future.cancel(true)` | 1,501.74 | 1,502.30 |
| Caller | Timeout observed | 1,501.92 | 1,501.93 |
| Caller | Call completed | 1,502.72 | 1,502.42 |
| Pool | Slot released | **3,727.82** | **1,501.98** |
| I/O reactor | Disconnect callback before restoration | — | 1,502.98 |
| Kernel | First sample missing the original socket before restoration | — | 1,590.82 |
| Network | Traffic restored | 2,316.83 | 2,314.18 |
| HTTP client | Original HTTP 200 headers received | 3,725.38 | — |

Jetty completed its local write while packets were being dropped. On 5.5.2, the client eventually received the original HTTP 200 headers in all 30 trials. On 5.7, the reactor reported a disconnect before restoration in every trial.

I used a monotonic clock within each client JVM and the guest’s UTC clock to correlate Jetty and network events. Cross-process timings are approximate. The kernel samples establish when I first observed the socket missing. They cannot establish the exact time the kernel reclaimed it.

### 3. Resource lifetime during one shared outage

The table compares both clients during the first shared outage with TCP keepalive and linger disabled. For each client, I measured all times, including follow-up events, from the start of its initial request. The rows group events by type. To see which event happened first, compare the timestamps within each column.

| Event | 5.5.2 (ms) | 5.7 (ms) |
|---|---:|---:|
| Initial request started | 0 | 0 |
| Caller completed | 1,517.85 | 1,506.39 |
| Original pool slot released | 3,705.20 | 1,505.42 |
| Reactor disconnected before restoration | — | 1,561.93 |
| Traffic restored | 2,396.40 | 2,401.87 |
| Follow-up started | 2,400.46 | 2,408.32 |
| Original HTTP 200 headers arrived | 3,701.57 | — |
| Follow-up acquisition failed | 3,703.02 | — |
| Follow-up completed | 3,706.63 (failure) | 3,037.17 (success) |

In this pair, 5.7 completed the follow-up while 5.5.2 was still waiting for the original response. On 5.5.2, the follow-up never reached Jetty.

### 4. Cancellation propagation

| Measurement | 5.5.2 | 5.7 |
|---|---:|---:|
| `cancel(true)` returned `true` | 30/30 | 30/30 |
| Median time inside `cancel(true)` | 0.03 ms | 0.77 ms |
| Median time from entering `cancel(true)` to pool release | 2,226.62 ms | 0.40 ms |
| Median time from caller completion to pool release | +2,225.50 ms | −0.44 ms |
| Original sockets still established in the last sample before restoration | 30/30 | 0/30 |
| Original responses received after caller timeout | 30/30 | 0/30 |

The faster return from `cancel(true)` on 5.5.2 concealed a much longer wait for pool capacity. The method’s return value confirmed cancellation of the future. It did not establish that the underlying HTTP exchange had stopped.

The caller and cancellation code ran on different threads. On 5.7 the negative median means the slot typically became free just before caller completion. In nine trials, release came afterward, with a maximum delay of 8.21 ms. I calculated each interval within a request, so it can differ from the difference between two column medians in section 2.

In a separate probe, Jetty held its response until 120 ms after cancellation. On reused connections, all 20 stock 5.5.2 trials still held the slot, as did all 20 stock 5.6.6 trials. All 20 stock 5.7 trials had disconnected. The 5.5.2 trace showed how the completed acquisition could replace the active exchange’s cancellation handler. Isolating the acquisition handler in a diagnostic build produced 20 prompt disconnects out of 20 reused trials. The paired outage experiment used unmodified Apache libraries with timing instrumentation in the client adapter.

### 5. Follow-up request timing

I submitted the follow-up a median 2.93 ms after restoration on 5.5.2 and 2.74 ms afterward on 5.7. **The clock below restarts at the follow-up’s own request start.**

| Follow-up event | 5.5.2 (ms) | 5.7 (ms) |
|---|---:|---:|
| Pool acquisition started | 1.10 | 0.97 |
| Pool slot acquired | — | 1.76 |
| New connection assigned | — | 7.07 |
| Request reached Jetty | — | 11.22 |
| Response headers received | — | 617.54 |
| Pool slot released | — | 620.42 |
| Acquisition failure callback | 1,405.32 | — |
| Caller completed | 1,408.01 (failure) | 621.21 (success) |
| **Success rate** | **0/30 (0%)** | **30/30 (100%)** |

On 5.5.2 the failure callback arrived a median 1,400.87 ms after acquisition began, despite the 800 ms limit. All 30 follow-ups reported the pool’s `DeadlineTimeoutException`. None acquired a connection, so the socket read timeout never governed these requests.

On 5.7 every follow-up acquired capacity, opened a new connection and reached Jetty. Both versions eventually returned to one available pool entry per client.

### 6. TCP keepalive and SO_LINGER

Each row covers five trials per version. Release times are medians from the initial request’s start. TCP keepalive, when enabled, used a one-second idle period, a one-second probe interval and three probes.

| Client `SO_LINGER` | TCP keepalive | 5.5.2 release (ms) | 5.7 release (ms) | 5.5.2 follow-ups | 5.7 follow-ups |
|---|---|---:|---:|---:|---:|
| Disabled | Off | 3,739 | 1,503 | 0/5 | 5/5 |
| Disabled | On | 3,723 | 1,505 | 0/5 | 5/5 |
| 0 s | Off | 3,729 | 1,502 | 0/5 | 5/5 |
| 0 s | On | 3,727 | 1,502 | 0/5 | 5/5 |
| 2 s | Off | 3,729 | 1,502 | 0/5 | 5/5 |
| 2 s | On | 3,723 | 1,502 | 0/5 | 5/5 |

The recovery outcome was the same across all six socket configurations for each version. Traffic returned before the configured TCP keepalive probes could exhaust their budget. The linger values describe settings verified when the socket opened. Apache can change linger during immediate shutdown. These results apply to brief packet loss while waiting for a response.

## Appendix 6 — Fresh vs. reused connections under sustained packet loss

**In the paired sustained-loss test, Apache Async 5.7 released all six reused connections promptly and only three of six fresh connections.** I then traced a fresh request that held the slot for another 4.51 seconds after the caller timed out.

I reported this fresh-connection cancellation race in [Apache HttpClient issue #3363](https://github.com/apache/httpcomponents-client/issues/3363).

### 1. What the experiment measured

I extended the outage in Appendix 5 beyond the six-second socket read timeout. This let me observe what finally freed the slot when application cancellation failed to stop the exchange.

| Setting | Sustained-loss tests |
|---|---|
| Clients | Apache HttpClient Async 5.5.2 with HttpCore 5.3.6 and 5.7 with HttpCore 5.5.1 |
| Transport | Direct HTTP/1.1 GET over loopback, automatic retries disabled |
| Server | Jetty 12.0.33 delayed response headers by 600 ms |
| Pool | One slot per client, 800 ms acquisition timeout |
| Connection selection | 1,100 ms pause between rounds. Idle eviction after 400 ms for fresh connections or 4,000 ms for reuse. Acquisition and connection assignment events verified the path. |
| Application deadline | 1,500 ms from exchange creation, before pool acquisition. The application timed out the caller and invoked `cancel(true)` with hard cancellation enabled. |
| Read settings | 6,000 ms socket timeout, Apache response timeout unset, 50 ms selector interval |
| TCP settings | `SO_LINGER` disabled. TCP keepalive off or enabled with 1 s idle, 1 s between probes and three probes. |
| Packet loss | After detecting that all requests had reached Jetty, the driver waited 80 ms before applying the packet-drop rules. Traffic stayed blocked in both directions until about 6.9 s after the round began. |
| Recovery | One follow-up GET per client after traffic returned |

The summary tables report separate medians from the client’s `requestStart` event. **Caller** is the recorded caller completion. **Release** is when the pool regained the slot. **Disconnect** is the client’s session-disconnection callback. It does not measure kernel socket reclamation or the end of TCP `TIME_WAIT`. A release counted as **prompt** if it occurred by 100 ms after caller completion. Cleanup sometimes ran before the caller completion event was logged.

### 2. Baseline results for 5.5.2

| Async | Connection | TCP keepalive | Caller (ms) | Release (ms) | Disconnect (ms) | Prompt releases |
|---|---|---|---:|---:|---:|---:|
| 5.5.2 | Fresh | Off | 1,502.55 | 1,501.95 | 1,502.58 | 3/3 |
| 5.5.2 | Fresh | On | 1,503.59 | 1,508.51 | 1,509.03 | 2/3 |
| 5.5.2 | Reused | Off | 1,502.99 | 6,034.10 | 6,034.47 | 0/3 |
| 5.5.2 | Reused | On | 1,503.75 | 4,125.44 | 4,126.31 | 0/3 |

The pool released the slot promptly in five of six trials with fresh connections. In the remaining trial, with keepalive enabled, the pool released the slot at 4,127 ms. All six reused connections remained leased after the application deadline. With keepalive off, median release tracked the six-second read timeout. With keepalive on, it came about 1.9 seconds earlier. All 12 follow-ups succeeded once traffic returned.

### 3. Paired comparison of 5.5.2 and 5.7

I ran eight clients through the same three outages, excluding warm-ups. This paired comparison is separate from the 5.5.2 baseline.

| Async | Connection | TCP keepalive | Caller (ms) | Release (ms) | Disconnect (ms) | Prompt releases |
|---|---|---|---:|---:|---:|---:|
| 5.5.2 | Fresh | Off | 1,511.18 | 1,510.84 | 1,511.06 | 3/3 |
| 5.5.2 | Fresh | On | 1,506.95 | 1,509.23 | 1,510.50 | 3/3 |
| 5.5.2 | Reused | Off | 1,508.84 | 6,036.34 | 6,058.62 | 0/3 |
| 5.5.2 | Reused | On | 1,508.12 | 4,102.06 | 4,104.49 | 0/3 |
| 5.7 | Fresh | Off | 1,508.93 | 1,520.42 | 1,521.08 | 2/3 |
| 5.7 | Fresh | On | 1,514.37 | 4,101.01 | 4,101.39 | 1/3 |
| 5.7 | Reused | Off | 1,507.48 | 1,506.50 | 1,507.68 | 3/3 |
| 5.7 | Reused | On | 1,508.12 | 1,504.02 | 1,508.51 | 3/3 |

On reused connections, prompt releases rose from **0/6 in 5.5.2 to 6/6 in 5.7**. All 24 callers timed out, all 24 outer cancellations returned true and all 24 follow-ups succeeded. By the time I restored traffic, every original lease had ended. A successful follow-up here says little about capacity immediately after the deadline.

On fresh 5.7 connections, three of six releases were late. In trial 3 with keepalive off, the caller received the timeout at **1,506.602 ms**. The pool released the slot at **6,062.520 ms**, and the client recorded the disconnect at **6,063.362 ms**. With keepalive on, the pool released the slot at 4,101.008 ms in trial 1 and 4,105.396 ms in trial 3. These six trials lacked internal cancellation tracing. The larger experiment below examined the mechanism separately.

### 4. Repeating the fresh-connection test on 5.7

I ran 20 shared outages on Alpine Linux with four virtual CPUs and Java 21.0.11. Eight client JVMs covered four modes with keepalive off and on. Each measured request used a verified fresh connection. The stock run used unmodified Apache libraries and inspected the cancellation target just before cancellation. The trace recorded dependency writes and the target actually cancelled. Part of this run overlapped the host’s delayed-response sweep, so scheduling conditions may have influenced the observed frequency.

| 5.7 mode | TCP keepalive | Caller (ms) | Release (ms) | Disconnect (ms) | Prompt releases |
|---|---|---:|---:|---:|---:|
| Stock | Off | 1,502.80 | 1,502.11 | 1,504.49 | 18/20 |
| Stock | On | 1,502.65 | 1,503.41 | 1,504.85 | 20/20 |
| Trace only | Off | 1,504.50 | 1,503.21 | 1,505.04 | 19/20 |
| Trace only | On | 1,502.53 | 1,502.21 | 1,503.76 | 20/20 |
| 30 ms pause | Off | 1,505.29 | 6,049.82 | 6,050.45 | 0/20 |
| 30 ms pause | On | 1,503.95 | 4,114.69 | 4,115.13 | 0/20 |
| Holder + 30 ms pause | Off | 1,504.62 | 1,503.01 | 1,504.88 | 20/20 |
| Holder + 30 ms pause | On | 1,504.70 | 1,502.70 | 1,504.93 | 20/20 |

The stock run had **two late releases in 40 requests**. The trace-only run had **one in 40**. All three occurred with TCP keepalive off. The medians above conceal the delay in these individual requests.

| Mode | TCP keepalive | Trial | Caller (ms) | Reactor event (ms) | Release (ms) | Disconnect (ms) |
|---|---|---:|---:|---|---:|---:|
| Stock | Off | 6 | 1,501.518 | `sessionTimeout` 6,051.830 | 6,053.554 | 6,054.245 |
| Stock | Off | 17 | 1,504.750 | `sessionTimeout` 6,046.100 | 6,046.891 | 6,047.149 |
| Trace only | Off | 5 | 1,553.896 | `sessionTimeout` 6,061.012 | 6,063.314 | 6,064.172 |

With the 30 ms pause, every keepalive-off request recorded `sessionTimeout` and every keepalive-on request recorded `sessionFailure`. Enabling keepalive moved median release from 6,049.82 to 4,114.69 ms. All 40 releases still missed the 100 ms window.

To test whether the order of operations explained the delay, I inserted a 30 ms pause after `connectEndpoint` returned and before its handle was registered. **All 40 releases were late.** I then installed a separate `ComplexCancellable` holder before starting the connection and stored the returned handle only inside it. With the same pause, **all 40 releases were prompt**. This was a diagnostic change to the test build. The forced runs cannot estimate how often the race occurs in normal use.

Across all four modes, the 160 callers timed out, all 160 outer cancellations returned true and all 160 follow-ups succeeded after restoration.

### 5. How cancellation missed the active exchange

In 5.7, the lease step uses a separate cancellation holder. The direct connect step in `AsyncConnectExec` still evaluates `connectEndpoint(...)` before it calls `operation.setDependency(...)`. A reactor thread can finish connecting and start HTTP execution during that interval. The initiating thread can then overwrite the active exchange’s cancellation handler with the already-completed connect future.

The following events came from trace-only trial 5 with keepalive off. All times are milliseconds from the client’s `requestStart` event.

| Elapsed (ms) | Layer | Observation |
|---:|---|---|
| 51.102 | Pool | Acquired an endpoint without an established connection. |
| 53.1325 | Reactor thread 34 | Registered the cancellation handler for HTTP execution. |
| 56.7558 | Initiating thread 55 | Replaced it with the completed connect future. |
| 71.635 | Jetty | Received the GET. |
| 159.558 | Network | Packet loss began in both directions. |
| 673.102 | Jetty | Recorded a local response write while traffic was blocked. |
| 1,549.755 | Application | The deadline fired. |
| 1,552.699 | Application | Invoked `cancel(true)`. |
| 1,552.8654 | Timer thread 37 | Selected the completed connect future. |
| 1,553.0738 | Connect future | Nested cancellation returned false. |
| 1,553.078 | Outer future | Cancellation returned true. |
| 1,553.896 | Caller | Recorded timeout completion. |
| 6,061.012 | Reactor | Reported a socket timeout. |
| 6,062.8887 | Client | Discarded the endpoint. |
| 6,063.314 | Pool | Released the slot, 4,509.418 ms after caller completion. |
| 6,064.172 | Client | Recorded session disconnection. |
| 6,851.466 | Network | Traffic resumed. |

The initiating thread replaced the active handler 3.6233 ms after the reactor installed it, **before Jetty received the request**. At the deadline the nested cancellation returned false, and the HTTP cancellation handler never ran. The other 39 trace-only requests selected HTTP execution and invoked that handler.

### 6. Reproducing the race without dropping packets

I had Jetty hold its response until the client finished checking the pool. Each request started with an empty pool. Five milliseconds after Jetty signalled arrival, I cancelled the request and polled the lease count for up to 100 ms. Then I let Jetty respond. This test used no artificial registration pause.

| Environment and submission method | Stock still leased | Traced still leased |
|---|---:|---:|
| Linux guest, eight concurrent JVMs, virtual-thread submission | 99/2,000 (4.95%) | 95/2,000 (4.75%) |
| macOS, one JVM at a time, direct submission | 0/1,000 | 0/1,000 |

In **all 95 traced Linux misses**, cancellation reached the completed connect future, returned false internally and skipped the HTTP cancellation handler. In the other **1,905** traced Linux requests, cancellation reached the active exchange. Holding the response open was enough to expose the race. This test ended the hold after sampling, so it cannot tell us how long those leases would otherwise have lasted.

The two environments differed in concurrency and submission method as well as operating system. The percentages describe these runs only. The practical consequence is that a caller timeout and a successful `cancel(true)` can coincide with a pool that still has no capacity for the next request.
