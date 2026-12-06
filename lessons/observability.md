# Distributed Observability: Metrics, Structured Logging & Distributed Tracing

## 1. Introduction
### What is this tool/concept?
**Observability** is the degree to which you can understand the internal state of a complex, distributed software system solely by observing its external outputs. In modern microservices, observability goes beyond primitive error reporting and rests upon the **Three Pillars of Observability**:
1. **Metrics**: Aggregatable numerical data representing system behavior over time (e.g. CPU load, active WebSocket connections, HTTP error rates).
2. **Logs**: Timestamped, structured records of discrete events (e.g. a JSON log emitted when a player deposits funds).
3. **Traces**: End-to-end journey maps of a single request as it cascades across network boundaries and multiple microservice hops.

### A simple, intuitive analogy for how it works
Imagine running a massive modern hospital:
* **Metrics (The Vital Signs Monitor)**: The heart rate monitor, blood pressure cuff, and thermometer. It beeps when heart rate exceeds 160 bpm or drops below 40. It doesn't tell you *why* the patient is sick, but it instantly warns you *that* the patient is crashing.
* **Logs (The Doctor's Progress Notes)**: Detailed written records: *"14:02 UTC - Dr. Smith administered 50mg of antibiotic to patient #42."* Very descriptive, but reading 50,000 pages of notes to spot an outbreak is impossible without search indexing.
* **Traces (The Patient's Chart & Itinerary)**: A barcode wristband attached to the patient upon arrival. You scan the wristband and see the complete timeline: 5 minutes in Waiting Room $\rightarrow$ 12 minutes in Triage $\rightarrow$ 45 minutes in MRI Scanner $\rightarrow$ 10 minutes in Pharmacy. You immediately pinpoint that the MRI scanner was the bottleneck.

### Where does it fit in the modern tech stack?
Observability wraps around every layer of CasinoCore:
* **Application Layer (Spring Boot)**: Uses **Micrometer** to expose Prometheus metrics, **Logback/SLF4J with MDC** for structured JSON logging, and **OpenTelemetry / Micrometer Tracing** to inject W3C trace contexts into HTTP and message headers.
* **Collector & Storage Layer**: **Prometheus** scrapes metrics via HTTP endpoints; **Grafana Loki** or Elasticsearch ingests logs; **Jaeger** or Grafana Tempo stores distributed trace spans.
* **Visualization & Alerting (Grafana)**: Unified dashboards displaying RED metrics, JVM garbage collection pauses, and automated alerts sent to PagerDuty or Slack.

```
[ Spring Boot Pod 1 ] ──(Metrics /actuator/prometheus)──► [ Prometheus Server ] ──► [ Grafana Dashboards ]
       │                                                          ▲
       ├──(Structured JSON Logs)────────► [ Grafana Loki ] ───────┤
       │                                                          │
       └──(OpenTelemetry Trace Spans)───► [ Tempo / Jaeger ] ─────┘
```

---

## 2. Why We Use It
### What problem does this solve?
1. **The Microservice Black Box (Needle in a Haystack)**: In a monolithic app, a stack trace tells the entire story. In CasinoCore, placing a bet involves the API Gateway, Auth Service, Bet Engine, Redis Lock, PostgreSQL Ledger, and Kafka Broker. When a player receives a `500 Internal Server Error`, identifying which node failed without distributed trace correlation is nearly impossible.
2. **Silent Performance Degradation**: A system may return `HTTP 200 OK` while its 99th percentile response latency creeps from 20ms to 4,500ms due to database connection pool starvation. Only metrics percentiles (p95, p99) detect this before customers churn.
3. **Post-Mortem Root Cause Analysis**: When an outage occurs at 3:00 AM, engineers need instant answers to three questions: *What broke? What caused it? Who was affected?*

### What did engineers do before this existed?
* **Unstructured Monolithic `System.out.println`**: Raw text lines written to local files like `/var/log/app.log`. Engineers ran manual `grep` and `awk` commands across individual server boxes via SSH.
* **Basic Server Ping Checks**: Monitoring tools only checked whether port 80 was responding, completely oblivious to application deadlocks, memory leaks, or dropped database transactions.

### What are the primary benefits for a business or engineering team?
* **Radical MTTR (Mean Time To Resolution) Reduction**: Drops incident troubleshooting time from hours to seconds by correlating trace IDs directly to logs and metric spikes.
* **Actionable SLAs and SLOs**: Provides statistical certainty regarding platform availability, uptime, and latency commitments.
* **Proactive Capacity Planning**: Visualizes JVM heap growth, connection pool saturation, and Kafka consumer lag before outages happen.

---

## 3. How It Works Internally
### High-level architecture (core engine, protocols, data structures)
#### 1. Prometheus Pull Model
Prometheus uses an **active scraping (pull) architecture**:
* Every Spring Boot pod exposes a lightweight HTTP scrape endpoint: `GET /actuator/prometheus`.
* The Prometheus server queries this endpoint at regular intervals (e.g. every 15 seconds) over TCP, pulls the plain-text metrics representation, and appends the samples into its Time Series Database (TSDB).
* Why Pull instead of Push? The monitoring server controls scrape load. If 1,000 application pods surge in traffic, they do not overwhelm the monitoring infrastructure with push floods.

```
# Sample Prometheus Text Metric Representation
http_server_requests_seconds_count{method="POST",uri="/api/v1/bets",status="200"} 45210
http_server_requests_seconds_sum{method="POST",uri="/api/v1/bets",status="200"} 124.52
jvm_memory_used_bytes{area="heap",id="G1 Survivor Space"} 10485760
```

#### 2. OpenTelemetry & Distributed Trace Propagation
Traces model a tree of **Spans**. A Span represents a single unit of work with a start time, duration, tags, and logs.
To trace across network boundaries, services propagate headers adhering to the **W3C Trace Context Specification**:
* `traceparent: 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01`
  * `00`: Version
  * `4bf92f3577b34da6a3ce929d0e0e4736`: Global `TraceId` (shared across all microservices for this request)
  * `00f067aa0ba902b7`: Parent `SpanId`
  * `01`: Trace flags (sampled)

```
[ Client Request ] (TraceId: abc1234)
       │
       ▼
[ Spring Boot Gateway ] ── (Span 1: duration 120ms)
       │
       ├──► [ Redis Lock ] ── (Span 2: duration 1.2ms)
       │
       ├──► [ PostgreSQL Ledger ] ── (Span 3: duration 14.5ms)
       │
       └──► [ Kafka Producer ] ── (Span 4: duration 3.1ms)
```

#### 3. Structured JSON Logging with Mapped Diagnostic Context (MDC)
Instead of unstructured human prose, production logs must be emitted as single-line JSON objects with machine-searchable keys. The SLF4J MDC uses Java `ThreadLocal` storage to inject context (`traceId`, `userId`, `ipAddress`) into every log statement automatically.

```json
{
  "timestamp": "2026-10-12T12:38:15.123Z",
  "level": "INFO",
  "thread": "http-nio-8080-exec-4",
  "logger": "com.casinocore.service.BetService",
  "message": "Bet placed successfully",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
  "spanId": "00f067aa0ba902b7",
  "userId": "usr_9912",
  "gameId": "crash_881",
  "betAmount": 100.00
}
```

### Key Frameworks & Monitoring Methodologies
1. **The RED Method (For Request-Driven Microservices)**:
   * **Rate**: How many requests per second is the service handling?
   * **Errors**: How many requests per second are failing (HTTP 5xx)?
   * **Duration**: How long do requests take (p50, p95, p99 latency histograms)?
2. **The USE Method (For Infrastructure & Resources)**:
   * **Utilization**: What percentage of time is the resource busy (CPU, Disk I/O)?
   * **Saturation**: How much extra work is waiting in line (Run queue, Connection pool waiting count)?
   * **Errors**: What is the count of hardware or OS error events?
3. **SLI / SLO / SLA Definitions**:
   * **SLI (Service Level Indicator)**: The actual measured metric: *"Percentage of `/api/v1/bets` requests returning < 200ms over 30 days."*
   * **SLO (Service Level Objective)**: The internal target goal agreed by the engineering team: *"SLI must be $\ge 99.9\%$."*
   * **SLA (Service Level Agreement)**: The external contract with users or partners with financial penalties: *"If uptime falls below $99.5\%$, customers receive a 10% credit."*

---

## 4. Real-Life Scenarios & Behaviors
### Scenario A: Local Development
* **Spring Boot `application.yml` Observability Setup**:
```yaml
management:
  endpoints:
    web:
      exposure:
        include: health, info, prometheus, metrics
  endpoint:
    health:
      show-details: always
  metrics:
    tags:
      application: casinocore-backend
      environment: local
  tracing:
    sampling:
      probability: 1.0 # Sample 100% of traces in development
```
* **MDC Filter Implementation**:
```java
@Component
public class CorrelationIdFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String correlationId = request.getHeader("X-Correlation-ID");
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = UUID.randomUUID().toString();
        }
        MDC.put("correlationId", correlationId);
        response.setHeader("X-Correlation-ID", correlationId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove("correlationId"); // Prevent ThreadLocal memory leak
        }
    }
}
```

### Scenario B: CI/CD & Testing
* **Verifying Metric Publishing in Integration Tests**:
```java
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MetricsIntegrationTest {

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void testBetPlacementIncrementsMetricCounter() {
        double initialCount = Optional.ofNullable(meterRegistry.find("casino.bets.count").counter())
                .map(Counter::count).orElse(0.0);

        restTemplate.postForEntity("/api/v1/bets", new BetRequest(new BigDecimal("50")), String.class);

        double updatedCount = meterRegistry.get("casino.bets.count").counter().count();
        assertEquals(initialCount + 1.0, updatedCount);
    }
}
```

### Scenario C: Production Scale
* **Sampling Rate Tuning (OpenTelemetry)**:
  At 50,000 requests per second, storing 100% of trace spans would generate terabytes of telemetry data, incurring immense network and storage cloud bills. In production, tracing uses **probabilistic sampling** (e.g. `sampling.probability: 0.05` to record 5% of normal traces), while forcing 100% retention on any trace containing an HTTP error or latency above 1,000ms (**Tail-Based Sampling**).
* **Prometheus Cardinality Explosions**:
  * *Critical Rule*: **Never** put high-cardinality values (e.g. `userId`, `betId`, or timestamps) into Prometheus metric tag labels!
  * `http_requests_total{uri="/api/bets", status="200"}` has low cardinality (~10 combinations).
  * `http_requests_total{userId="usr_123"}` creates 1,000,000 separate time-series chunks in Prometheus RAM, causing immediate Out-Of-Memory crashes! High-cardinality metadata belongs in **Logs** and **Traces**, never in metrics tags.

### Scenario D: Failure & Recovery
* **Identifying Database Connection Pool Starvation via Grafana**:
  * *Symptom*: Player API latencies suddenly jump to 30,000ms.
  * *Diagnosis*: Engineer opens Grafana and inspects HikariCP metrics:
    `hikaricp_connections_pending` spikes to 150, while `hikaricp_connections_active` is pegged at 10 (the maximum pool limit).
    Every Spring Boot request thread is blocked waiting for an available JDBC connection.
  * *Resolution*: Traces reveal an unindexed `SELECT * FROM game_history` query executing inside a transaction, holding the connection open for 8 seconds. Adding an index drops query latency to 2ms, draining the pending connection queue instantly.

---

## 5. Interview Cheat Sheet
### Top 3 questions recruiters/senior engineers ask about this topic

#### 1. What are the Three Pillars of Observability, and when do you use each during an incident?
*Model Answer*:
"The Three Pillars are Metrics, Logs, and Traces. 
1. **Metrics** are numerical, aggregatable time-series data ideal for alerting and trend detection. You use metrics to discover *that* an issue is occurring (e.g., HTTP 5xx error rate spikes or CPU utilization reaches 98%).
2. **Traces** visualize the request lifecycle across distributed service boundaries. You use traces to isolate *where* the issue is occurring (e.g., discovering that 95% of total request duration is spent inside a specific database query).
3. **Logs** are structured, contextual timestamped messages. Once the trace pinpoints the failing service and Span ID, you query logs with the matching `TraceId` to uncover *why* it failed (e.g., reading the exact SQL constraint violation or null pointer exception)."

#### 2. What is a Prometheus 'cardinality explosion', and how do you prevent it?
*Model Answer*:
"A cardinality explosion occurs when metric labels contain high-cardinality, unbounded values—such as UUIDs, user IDs, email addresses, or unnormalized URLs. In Prometheus, every unique combination of label key-value pairs creates a new persistent time series in memory and on disk. Generating millions of unique series exhausts server RAM, degrades scrape performance, and crashes the TSDB. To prevent it, we enforce strict metric naming policies: labels must only contain bounded, low-cardinality enumerations (e.g. HTTP status code, HTTP method, region, or environment), while unique entity IDs are strictly placed in structured JSON logs or distributed trace tags."

#### 3. How do you implement distributed trace propagation across asynchronous message brokers like Kafka?
*Model Answer*:
"Distributed tracing across asynchronous boundaries relies on W3C Trace Context headers. When a producer service sends an event to Kafka, the OpenTelemetry or Micrometer interceptor injects the current `traceparent` (containing `TraceId` and `SpanId`) directly into the Kafka Record Headers (`RecordHeader("traceparent", bytes)`). When the consumer service reads the message from the partition, its Kafka listener extracts the header, restores the trace context, and starts a child span. This links the asynchronous downstream processing back to the originating user request in the unified distributed trace timeline."

### Keywords you must mention in an interview
* **Three Pillars: Metrics, Structured Logs, Distributed Traces**
* **Prometheus Pull Model vs Push Model**
* **RED Method (Rate, Errors, Duration) & USE Method**
* **SLI, SLO, SLA Definitions**
* **W3C TraceContext (`traceparent`, `TraceId`, `SpanId`)**
* **MDC (Mapped Diagnostic Context) & ThreadLocal Cleanup**
* **Metric Cardinality Explosions & Tag Boundaries**
* **Tail-Based Sampling vs Head-Based Sampling**
