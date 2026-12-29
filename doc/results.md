# SO_TIMEOUT experiments · independent rerun

All times are milliseconds. Each column gives a separate median unless marked otherwise. Warm-ups are excluded. Caller completion, pool release and client disconnect are distinct events timed from submission. Disconnect does not establish when TCP state disappeared. A dash means no observation or no applicable event.

**Main finding.** During brief loss, Async 5.5.2 and 5.7 both reported the application deadline near 1.5 seconds. The paired run below separates this caller-visible result from the availability of the only pool slot. The fresh-connection trials test a different race.

## 1. Delayed Jetty response · Table 1 and Appendix 3

| Read / response | Client | Idle | Initial n | Lease | Jetty completion | Failed acquisition | Queued failures |
|---|---:|---:|---:|---:|---:|---:|---:|
| 500 / 500 | Classic | 200 | 16 | 524.51 | 2,610.75 | — | 0/8 |
| 500 / 500 | Classic | 3000 | 16 | 524.79 | 2,611.68 | — | 0/8 |
| 500 / 500 | Classic | both | 32 | 524.79 | 2,611.50 | — | 0/16 |
| 500 / 500 | Async | 200 | 16 | 515.15 | 2,609.23 | — | 0/8 |
| 500 / 500 | Async | 3000 | 16 | 515.67 | 2,610.31 | — | 0/8 |
| 500 / 500 | Async | both | 32 | 515.66 | 2,609.79 | — | 0/16 |
| 2,000 / 500 | Classic | 200 | 16 | 525.92 | 2,607.53 | — | 0/8 |
| 2,000 / 500 | Classic | 3000 | 16 | 522.51 | 2,606.86 | — | 0/8 |
| 2,000 / 500 | Classic | both | 32 | 524.40 | 2,607.23 | — | 0/16 |
| 2,000 / 500 | Async | 200 | 16 | 517.04 | 2,607.42 | — | 0/8 |
| 2,000 / 500 | Async | 3000 | 16 | 514.89 | 2,607.03 | — | 0/8 |
| 2,000 / 500 | Async | both | 32 | 515.45 | 2,607.11 | — | 0/16 |
| 2,000 / unset | Classic | 200 | 16 | 2,012.32 | 2,606.61 | 804.14 | 8/8 |
| 2,000 / unset | Classic | 3000 | 16 | 2,012.24 | 2,607.15 | 803.50 | 8/8 |
| 2,000 / unset | Classic | both | 32 | 2,012.24 | 2,607.04 | 803.98 | 16/16 |
| 2,000 / unset | Async | 200 | 16 | 2,028.56 | 2,606.24 | 1,907.59 | 8/8 |
| 2,000 / unset | Async | 3000 | 16 | 2,028.45 | 2,605.61 | 1,906.44 | 8/8 |
| 2,000 / unset | Async | both | 32 | 2,028.56 | 2,606.12 | 1,907.43 | 16/16 |

Jetty delayed headers by 2,600 ms. Each client sent four GETs, then two more 120 ms later. Each setting had one warm-up and four measured batches. “Both” combines the idle settings. Lease starts at acquisition. Failed acquisition starts when the request enters the pool queue. The 800 ms acquisition timeout applied to requests that never reached Jetty. The 500 ms response override kept lease durations near half a second even with a 2,000 ms socket default.

## 2. Brief outage · Table 2 and Appendix 4

| 5.5.2 client | Limit | Caller | Release | Disconnect before restore | Follow-up duration | Succeeded |
|---|---:|---:|---:|---:|---:|---:|
| Async | deadline | 1,502.33 | 3,725.89 | — | 1,400.16 | 0/30 |
| Async | response | 1,523.18 | 1,522.18 | 1,522.56 | 620.69 | 30/30 |
| Classic | deadline | 1,502.14 | 1,501.94 | 1,501.61 | 622.96 | 30/30 |
| Classic | response | 1,515.42 | 1,513.51 | 1,510.76 | 623.16 | 30/30 |

Jetty waited 600 ms. After receipt, the guest dropped loopback traffic in both directions and restored it at least 2,200 ms after submission. Each one-slot client used a 6,000 ms socket timeout and either a 1,500 ms response timeout or a 1,500 ms application deadline. The follow-up started after restoration. Its duration includes failures. Each group covers five rounds per combination of two keepalive and three linger settings.

## 3. Shared brief outages · Appendix 5

| Async | Limit | Caller | Release | Disconnect before restore | Leased at restore | Follow-ups OK |
|---|---:|---:|---:|---:|---:|---:|
| 5.7 | deadline | 1,502.42 | 1,501.98 | 1,502.98 | 0/30 | 30/30 |
| 5.7 | response | 1,524.73 | 1,522.03 | 1,524.12 | 0/30 | 30/30 |
| 5.5.2 | deadline | 1,502.72 | 3,727.82 | — | 30/30 | 0/30 |
| 5.5.2 | response | 1,525.84 | 1,523.39 | 1,524.25 | 0/30 | 30/30 |

## 4. Application deadline by layer

| Event | 5.5.2 | 5.7 |
|---|---:|---:|
| Acquired | 2.29 | 1.57 |
| Jetty arrival | 9.05 | 7.93 |
| Packet loss began | 111.46 | 108.37 |
| Jetty local write | 612.56 | 612.18 |
| Deadline fired | 1,500.52 | 1,500.36 |
| Entered cancel | 1,501.71 | 1,501.56 |
| Returned from cancel | 1,501.74 | 1,502.30 |
| Cancellations accepted out of 30 | 30 | 30 |
| Time inside cancel | 0.03 | 0.77 |
| Caller completed | 1,502.72 | 1,502.42 |
| Traffic restored | 2,316.83 | 2,314.18 |
| Original response headers | 3,725.38 | — |
| Pool released | 3,727.82 | 1,501.98 |
| Release minus caller | 2,225.50 | -0.44 |
| Follow-up submitted | 2,317.81 | 2,318.60 |
| Follow-up pool wait | 1,400.87 | 0.62 |
| Follow-up arrival from its submission | — | 11.22 |
| Follow-up duration | 1,408.01 | 621.21 |

Intervals are calculated per request. A negative lag means the release was recorded first. The two versions returned true from cancellation even when the original request continued to occupy the pool. The 5.5.2 follow-ups that failed acquisition never reached Jetty.

## 5. Socket settings during the paired deadline test

| Version | Linger (s) | TCP keepalive | Caller | Release | Follow-ups OK |
|---|---:|---:|---:|---:|---:|
| 5.5.2 | 0 | Off | 1,501.91 | 3,729.07 | 0/5 |
| 5.5.2 | 0 | On | 1,502.14 | 3,726.68 | 0/5 |
| 5.5.2 | 2 | Off | 1,502.58 | 3,728.85 | 0/5 |
| 5.5.2 | 2 | On | 1,502.11 | 3,722.92 | 0/5 |
| 5.5.2 | Off | Off | 1,504.00 | 3,739.18 | 0/5 |
| 5.5.2 | Off | On | 1,505.38 | 3,723.31 | 0/5 |
| 5.7 | 0 | Off | 1,502.29 | 1,501.53 | 5/5 |
| 5.7 | 0 | On | 1,501.53 | 1,502.00 | 5/5 |
| 5.7 | 2 | Off | 1,502.90 | 1,501.81 | 5/5 |
| 5.7 | 2 | On | 1,503.18 | 1,502.00 | 5/5 |
| 5.7 | Off | Off | 1,504.13 | 1,502.86 | 5/5 |
| 5.7 | Off | On | 1,505.41 | 1,504.97 | 5/5 |

## 6. Sustained loss · Appendix 6

| Run | Async | Connection | TCP keepalive | Caller | Release | Disconnect | Prompt | Follow-ups OK |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline | 5.5.2 | fresh | Off | 1,502.55 | 1,501.95 | 1,502.58 | 3/3 | 3/3 |
| Baseline | 5.5.2 | fresh | On | 1,503.59 | 1,508.51 | 1,509.03 | 2/3 | 3/3 |
| Baseline | 5.5.2 | reuse | Off | 1,502.99 | 6,034.10 | 6,034.47 | 0/3 | 3/3 |
| Baseline | 5.5.2 | reuse | On | 1,503.75 | 4,125.44 | 4,126.31 | 0/3 | 3/3 |
| Paired | 5.5.2 | fresh | Off | 1,511.18 | 1,510.84 | 1,511.06 | 3/3 | 3/3 |
| Paired | 5.5.2 | fresh | On | 1,506.95 | 1,509.23 | 1,510.50 | 3/3 | 3/3 |
| Paired | 5.5.2 | reuse | Off | 1,508.84 | 6,036.34 | 6,058.62 | 0/3 | 3/3 |
| Paired | 5.5.2 | reuse | On | 1,508.12 | 4,102.06 | 4,104.49 | 0/3 | 3/3 |
| Paired | 5.7 | fresh | Off | 1,508.93 | 1,520.42 | 1,521.08 | 2/3 | 3/3 |
| Paired | 5.7 | fresh | On | 1,514.37 | 4,101.01 | 4,101.39 | 1/3 | 3/3 |
| Paired | 5.7 | reuse | Off | 1,507.48 | 1,506.50 | 1,507.68 | 3/3 | 3/3 |
| Paired | 5.7 | reuse | On | 1,508.12 | 1,504.02 | 1,508.51 | 3/3 | 3/3 |

The outage continued until about 6.9 seconds after submission. Idle eviction was 400 ms for fresh connections and 4,000 ms for reuse, with 1,100 ms between rounds. TCP keepalive used one second idle, one second between probes and three probes. Linger was disabled. Prompt means released by 100 ms after caller completion. Each three-trial cell is a small sample. Follow-ups after the long outage test recovery only after the read timeout had elapsed.

## 7. Fresh 5.7 connections under sustained loss

| Mode | TCP keepalive | Caller | Release | Disconnect | Prompt | Follow-ups OK |
|---|---:|---:|---:|---:|---:|---:|
| Stock | Off | 1,502.80 | 1,502.11 | 1,504.49 | 18/20 | 20/20 |
| Stock | On | 1,502.65 | 1,503.41 | 1,504.85 | 20/20 | 20/20 |
| Trace only | Off | 1,504.50 | 1,503.21 | 1,505.04 | 19/20 | 20/20 |
| Trace only | On | 1,502.53 | 1,502.21 | 1,503.76 | 20/20 | 20/20 |
| 30 ms pause | Off | 1,505.29 | 6,049.82 | 6,050.45 | 0/20 | 20/20 |
| 30 ms pause | On | 1,503.95 | 4,114.69 | 4,115.13 | 0/20 | 20/20 |
| Holder + pause | Off | 1,504.62 | 1,503.01 | 1,504.88 | 20/20 | 20/20 |
| Holder + pause | On | 1,504.70 | 1,502.70 | 1,504.93 | 20/20 | 20/20 |

Twenty shared outages crossed four modes with two keepalive settings. The diagnostic pause delayed registration of the returned connect handle. The holder isolated it from the active exchange. Both changes were confined to experimental builds. The forced cases cannot estimate natural frequency.

## 8. Individual late releases without an injected pause

| Mode | Trial | TCP keepalive | Caller | Release | Disconnect | Extra wait |
|---|---:|---:|---:|---:|---:|---:|
| stock | 6 | Off | 1,501.52 | 6,053.55 | 6,054.24 | 4,552.04 |
| stock | 17 | Off | 1,504.75 | 6,046.89 | 6,047.15 | 4,542.14 |
| trace | 5 | Off | 1,553.90 | 6,063.31 | 6,064.17 | 4,509.42 |

Trial 5 registered HTTP execution at 53.1325 ms. The connect handle replaced it at 56.7558 ms. Cancellation selected connectEndpoint at 1552.8654 ms and nested cancellation returned false at 1553.0738 ms. The outer future returned True at 1553.078 ms. The reactor reported sessionTimeout at 6061.012 ms. Endpoint discard followed at 6062.8887 ms.

See [Apache HttpClient issue #3363](https://github.com/apache/httpcomponents-client/issues/3363). The traced failures identify the selected handler. Stock timing alone cannot prove that each outlier followed this exact sequence.

## 9. Held responses without packet loss

| Environment | Mode | Still leased at 100 ms | Share | Late with connect target and no HTTP cancel |
|---|---:|---:|---:|---:|
| Linux, eight JVMs | stock | 99/2000 | 4.95% | — |
| Linux, eight JVMs | trace | 95/2000 | 4.75% | 95 |
| macOS, single JVM | stock | 0/1000 | 0.00% | — |
| macOS, single JVM | trace | 0/1000 | 0.00% | 0 |

Jetty held each response until the pool check. Cancellation followed arrival by 5 ms. Linux used virtual-thread submission and macOS used direct submission. The comparison cannot isolate an operating system effect.

## 10. Separate acquisition cancellation probe · Appendix 5

| Version | Mode | Connection | Accepted / 20 | Disconnected / 20 | Still leased / 20 |
|---|---:|---:|---:|---:|---:|
| 5.5.2 | stock | fresh | 20 | 20 | 0 |
| 5.5.2 | stock | reuse | 20 | 0 | 20 |
| 5.5.2 | trace | fresh | 20 | 20 | 0 |
| 5.5.2 | trace | reuse | 20 | 0 | 20 |
| 5.5.2 | guard | fresh | 20 | 20 | 0 |
| 5.5.2 | guard | reuse | 20 | 20 | 0 |
| 5.6.6 | stock | fresh | 20 | 20 | 0 |
| 5.6.6 | stock | reuse | 20 | 0 | 20 |
| 5.7 | stock | fresh | 20 | 20 | 0 |
| 5.7 | stock | reuse | 20 | 20 | 0 |

The direct probe cancelled 50 ms after Jetty received each request and checked the pool 120 ms later, before allowing a response. Here the diagnostic guard protects acquisition. The holder in section 7 protects the later connect step.

Run identifiers for this report are read-idle-eaf1102e, short-read-linux-1798514256, paired-1798514355, short-read-paired-1798514454, sustained-pair-1798514495, race-1798514120, held-1798514547, mac-1798514571, probe-1798514756.
