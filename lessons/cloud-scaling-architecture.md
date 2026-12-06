# Cloud-Native Scaling & High-Availability Architecture

## 1. Introduction
### What is this tool/concept?
**Cloud-Native Scaling** is the architectural design and operational discipline that allows a software platform to adapt seamlessly to fluctuating workloads by dynamically allocating computational, network, and storage resources without human intervention or application downtime.

It relies on **Stateless Microservices**, multi-tier **Load Balancing (L4 vs. L7)**, automated container orchestration via **Kubernetes Horizontal Pod Autoscaling (HPA)**, and optimized database scaling strategies including **Connection Multiplexing (HikariCP, PgBouncer, AWS RDS Proxy)** and **Read-Write Database Separation (Primary writes vs. Replica reads)**.

### A simple, intuitive analogy for how it works
Imagine a supermarket expanding its customer operations:
* **Vertical Scaling (Scaling Up)**: You hire one giant cashier and give them a bigger desk, 10 hands, and a mega-register. Eventually, human biology reaches a physical limit (motherboard memory bus, CPU socket limits), and if the giant sneezes or faints, the entire store shuts down.
* **Horizontal Scaling (Scaling Out)**: You build 20 identical checkout lanes. When the store is empty at 7:00 AM, 2 lanes are open. When evening rush hour hits, an automated store manager opens 18 additional lanes (Horizontal Pod Autoscaling).
* **The Manager & Traffic Director (Load Balancers)**:
  * *L4 Load Balancer*: The parking lot attendant directing incoming cars to lane groups based strictly on lane numbers (IP and Port), without looking inside the car trunks.
  * *L7 Load Balancer*: The host at the front door who inspects customer coupons, language preferences, and shopping carts (HTTP paths, headers, cookies) before guiding them to specialized express lanes.
* **The Stockroom Bottleneck (Database Connection Pooling)**: Even with 20 checkout lanes, they all share one stockroom inventory terminal (PostgreSQL). If all 20 cashiers crowd into the tiny door simultaneously, they cause a human traffic jam. You place an intermediary stockroom dispatcher with a walkie-talkie (PgBouncer) who multiplexes all cashier requests over a few clean lines.

### Where does it fit in the modern tech stack?
Cloud-Native architecture coordinates all infrastructure layers supporting CasinoCore:
* **Edge & Traffic Ingress**: AWS Route53 (DNS) $\rightarrow$ AWS Network Load Balancer (L4) $\rightarrow$ Application Load Balancer / Ingress Controller (L7) handling SSL termination and path routing.
* **Compute (Kubernetes / EKS)**: Stateless Spring Boot pods running inside Docker containers, scaling dynamically from 3 to 50 replicas based on CPU/Memory and custom Prometheus metrics (e.g. active bets/sec).
* **Connection Multiplexing Layer**: PgBouncer / AWS RDS Proxy pooling database connections between application pods and PostgreSQL.
* **Data Persistence Layer (Amazon Aurora / PostgreSQL Cluster)**: A single read-write Primary database instance streaming transaction WAL logs to multiple auto-scaling Read Replicas across multiple Availability Zones (AZs).

```
[ Internet Traffic / Players ]
               │
               ▼
   [ L4 NLB ] (TCP / TLS Pass-Through, extreme throughput)
               │
               ▼
   [ L7 ALB / Ingress ] (HTTP Routing: /ws -> WS pods, /api -> REST pods)
               │
   ┌───────────┴───────────┐
   ▼                       ▼
[ Spring Boot Pod 1 ]   [ Spring Boot Pod N ]  (Auto-scaled via Kubernetes HPA)
   │                       │
   │ (HikariCP Pool: 10)   │ (HikariCP Pool: 10)
   └───────────┬───────────┘
               ▼
    [ PgBouncer / RDS Proxy ]  (Multiplexes 500 app conns -> 50 DB conns)
         │               │
 (Writes)│               │(Reads)
         ▼               ▼
 [ Primary DB (R/W) ] ──► [ Read Replicas (Read-Only) ]
    (PostgreSQL)         (Replication Stream)
```

---

## 2. Why We Use It
### What problem does this solve?
1. **Flash-Crowd Traffic Spikes**: A major sports betting event or casino promotional jackpot announcement can cause traffic to surge from 2,000 to 100,000 active players in 90 seconds. Static infrastructure crashes under sudden spikes; automated cloud scaling adapts elastically.
2. **The "Stateless Service, Bottlenecked Database" Anti-Pattern**: Developers often assume scaling application pods from 10 to 100 solves scaling bottlenecks. However, if each pod configures a default pool of 30 database connections, 100 pods attempt 3,000 simultaneous connections to PostgreSQL. PostgreSQL crashes with `FATAL: sorry, too many clients already`.
3. **High Availability (Zero Single Point of Failure)**: Hardware dies, cloud availability zones experience fiber cuts, and servers run out of memory. Cloud-native architectures guarantee continuous operation through self-healing replication and automated failovers.

### What did engineers do before this existed?
* **Monolithic Bare-Metal Overprovisioning**: Companies bought and racked expensive physical servers sized for peak New Year's Eve traffic, leaving 90% of expensive CPU capacity idle for 360 days a year.
* **Session Affinity (Sticky Sessions)**: Application servers stored user HTTP sessions in local server memory. If a server crashed, every user connected to that server was logged out and lost their game state.

### What are the primary benefits for a business or engineering team?
* **Elastic Cost Optimization**: Pay only for compute instances actively consumed; pods scale down to baseline minimums during off-peak night hours.
* **High Availability & 99.99% Uptime**: Seamless rolling updates and multi-AZ database failover mean zero maintenance downtime windows.
* **Predictable Performance**: p99 latencies remain stable regardless of whether the platform is serving 500 or 50,000 concurrent players.

---

## 3. How It Works Internally
### High-level architecture (core engine, protocols, data structures)
#### 1. Layer 4 vs. Layer 7 Load Balancing
* **Layer 4 (Transport Layer - e.g. AWS NLB, HAProxy TCP mode)**:
  Operates strictly on IP addresses and TCP/UDP ports. It does not terminate TLS or inspect HTTP headers, payloads, or cookies. It routes packets with microsecond latency and can handle millions of requests per second. Ideal for raw WebSocket connections and high-volume ingress.
* **Layer 7 (Application Layer - e.g. AWS ALB, NGINX, Envoy)**:
  Terminates TLS/HTTPS, parses HTTP headers, inspects URL paths (`/api/v1/games` vs `/ws/casino`), and extracts JSON payloads or cookies. Enables path-based routing, header rewrites, gRPC routing, and WAF (Web Application Firewall) inspection, at the cost of slight CPU overhead for packet parsing.

#### 2. Kubernetes Horizontal Pod Autoscaler (HPA)
The HPA controller runs a control loop (evaluating every 15 seconds) comparing current resource metrics against configured target utilization:
$$\text{Desired Pods} = \left\lceil \text{Current Pods} \times \left( \frac{\text{Current Metric Value}}{\text{Target Metric Value}} \right) \right\rceil$$
When CPU utilization exceeds 70%, or custom Prometheus metrics (e.g. `http_requests_per_second > 1000`) fire, HPA issues scale commands to the Deployment replica set.

#### 3. Database Connection Pooling Hierarchy: HikariCP vs. PgBouncer
To understand connection scaling, distinguish between **Client Connection Pooling** and **Server Connection Multiplexing**:

```
[ JVM (Spring Boot) ]
  └── HikariCP Pool (e.g., maximumPoolSize = 10)
        │
        │ (10 persistent TCP connections per pod x 50 pods = 500 TCP connections)
        ▼
[ PgBouncer / AWS RDS Proxy ]
  └── Transaction Pooling Mode
        │
        │ (Reuses 40 dedicated server backend connections to PostgreSQL)
        ▼
[ PostgreSQL Server ]
  └── max_connections = 60 (Preserves RAM and eliminates CPU context switching)
```

* **HikariCP (Application-Level Pool)**:
  Runs inside the JVM. It eliminates the 50ms latency of opening a new TCP + TLS + database authentication handshake for every HTTP request by maintaining a pool of pre-warmed database connections in memory.
* **PgBouncer / AWS RDS Proxy (Infrastructure-Level Multiplexer)**:
  PostgreSQL uses a process-per-connection architecture (~2–10MB RAM per connection). Running thousands of direct connections wastes gigabytes of RAM and saturates the OS scheduler.
  * In **Transaction Pooling Mode**, PgBouncer assigns a physical PostgreSQL connection to an application client *only for the exact duration of a database transaction*. As soon as the transaction commits, the physical connection is returned to the shared pool, allowing 1,000 application threads to share 50 PostgreSQL server connections!

#### 4. Read/Write Splitting (Primary vs. Read Replicas)
In high-performance gaming, 80-90% of database queries are read-only (fetching game history, checking player tier, viewing leaderboards), while only 10-20% are financial writes (placing bets, crediting payouts).
* **Primary Database**: Handles 100% of mutating `INSERT`, `UPDATE`, `DELETE` operations and streams WAL records asynchronously (or synchronously) to replicas.
* **Read Replicas**: Multiple read-only database nodes serving `SELECT` queries.
* **Routing in Spring Boot**: Implemented using an `AbstractRoutingDataSource`:
```java
public class TransactionRoutingDataSource extends AbstractRoutingDataSource {
    @Override
    protected Object determineCurrentLookupKey() {
        return TransactionSynchronizationManager.isCurrentTransactionReadOnly() 
                ? DataSourceType.READ_REPLICA 
                : DataSourceType.PRIMARY;
    }
}
```

---

## 4. Real-Life Scenarios & Behaviors
### Scenario A: Local Development
* **Simulating Read-Write DataSources Locally**:
```yaml
# Docker Compose with Primary and Replica
services:
  postgres-primary:
    image: postgres:16-alpine
    container_name: postgres-primary
    environment:
      POSTGRES_DB: casinocore
      POSTGRES_USER: admin
      POSTGRES_PASSWORD: secretpassword
    ports:
      - "5432:5432"

  pgbouncer:
    image: edoburu/pgbouncer:latest
    container_name: casinocore-pgbouncer
    ports:
      - "6432:6432"
    environment:
      DB_HOST: postgres-primary
      DB_PORT: 5432
      DB_USER: admin
      DB_PASSWORD: secretpassword
      POOL_MODE: transaction
      MAX_CLIENT_CONN: 1000
      DEFAULT_POOL_SIZE: 20
```

### Scenario B: CI/CD & Testing
* **Load & Autoscaling Testing via k6**:
  Automated performance benchmarks run during staging CI pipelines to verify HPA autoscaling policies:
```javascript
import http from 'k6/http';
import { check, sleep } from 'k6';

export const options = {
  stages: [
    { duration: '30s', target: 50 },  // Ramp up to 50 virtual users
    { duration: '1m', target: 500 },  // Spike to 500 virtual users (Trigger HPA)
    { duration: '30s', target: 0 },   // Scale down
  ],
};

export default function () {
  const res = http.get('http://staging.casinocore.io/api/v1/games/crash/history');
  check(res, { 'status is 200': (r) => r.status === 200 });
  sleep(0.1);
}
```

### Scenario C: Production Scale
* **Kubernetes HPA Manifest with Custom Metrics**:
```yaml
apiVersion: autoscaling/v2
kind: HorizontalPodAutoscaler
metadata:
  name: casinocore-api-hpa
spec:
  scaleTargetRef:
    apiVersion: apps/v1
    kind: Deployment
    name: casinocore-backend
  minReplicas: 3
  maxReplicas: 40
  metrics:
  - type: Resource
    resource:
      name: cpu
      target:
        type: Utilization
        averageUtilization: 65
  - type: Pods
    pods:
      metric:
        name: http_requests_per_second
      target:
        type: AverageValue
        averageValue: 1200
  behavior:
    scaleDown:
      stabilizationWindowSeconds: 300 # Prevent flapping
```

### Scenario D: Failure & Recovery
* **Replication Lag & The "Read-Your-Own-Writes" Anomaly**:
  * *The Bug*: Player Alice deposits $100. The write commits on the Primary database. Alice is immediately redirected to her account page, which issues a `SELECT` against a Read Replica. Because replication is asynchronous, the replica is lagging by 150ms. Alice sees a balance of $0 and panics!
  * *The Solution*: Enforce **Read-After-Write Consistency**:
    1. After any mutating write, the user's session is flagged with a timestamp cookie: `last_write_timestamp = NOW()`.
    2. For the subsequent 2 seconds, all read queries for this user are pinned directly to the **Primary** database instead of the Read Replica.
* **Failover of the Primary Node**:
  If the AWS Aurora / PostgreSQL Primary experiences physical hardware failure:
  1. The cluster monitoring health check misses heartbeats.
  2. The most up-to-date Read Replica is automatically promoted to Primary.
  3. The cluster DNS record / RDS Proxy target updates within 15–30 seconds.
  4. HikariCP detects broken connections, purges its pool, and establishes fresh connections to the newly promoted Primary without requiring pod restarts.

---

## 5. Interview Cheat Sheet
### Top 3 questions recruiters/senior engineers ask about this topic

#### 1. What is the difference between an L4 and an L7 Load Balancer, and how do you combine them in an enterprise architecture?
*Model Answer*:
"An L4 Load Balancer operates at the transport layer (TCP/UDP), forwarding packets without inspecting application payloads or decrypting TLS. It delivers ultra-high throughput and microsecond latency with minimal CPU overhead. An L7 Load Balancer operates at the application layer (HTTP/HTTPS/gRPC), terminating TLS and inspecting headers, cookies, and URI paths, enabling smart features like path-based routing (`/api` vs `/ws`), sticky sessions, and Web Application Firewall (WAF) filtering. In an enterprise cloud architecture, we place an L4 load balancer (like AWS NLB) at the outer edge for massive, DDoS-resistant ingress, which forwards traffic to an L7 load balancer (like AWS ALB or NGINX Ingress) for fine-grained routing to microservices."

#### 2. Why does scaling application pods horizontally often cause database failures, and how does PgBouncer or AWS RDS Proxy resolve this?
*Model Answer*:
"When application pods scale out from 5 to 50, if each pod maintains a connection pool of 20 connections via HikariCP, the total open connections to PostgreSQL surge from 100 to 1,000. PostgreSQL forks an OS process per connection, consuming RAM and causing heavy CPU context-switching, leading to connection exhaustion (`FATAL: too many connections`). Adding connection poolers like PgBouncer or AWS RDS Proxy solves this through **Transaction Pooling**: application pods connect to the proxy, but the proxy only holds a physical PostgreSQL connection while a query or transaction is actively executing. As soon as the transaction commits, the physical connection is immediately reused for another client, allowing thousands of application threads to be multiplexed efficiently across just 50 to 100 physical database connections."

#### 3. How do you resolve the 'Replication Lag' anomaly when separating database traffic between Primary writes and Replica reads?
*Model Answer*:
"Replication lag occurs because asynchronous streaming replication takes milliseconds to replicate WAL records from the Primary to Read Replicas. If a user performs a write and immediately reads their data, the replica may return stale state (violating Read-Your-Own-Writes consistency). We resolve this using three strategies:
1. **Context-Aware Routing**: Pinning queries to the Primary for a short time window (e.g. 2-3 seconds) immediately following any mutating request from that specific user.
2. **Strict Transactional Boundaries**: Ensuring any read that directly affects critical business logic within the same workflow executes inside a read-write transaction directed to the Primary.
3. **Replication Lag Monitoring & Shedding**: Load balancers remove replicas from the read pool if their replication lag exceeds a strict threshold (e.g. > 100ms)."

### Keywords you must mention in an interview
* **Stateless Microservices & Horizontal Scaling (HPA)**
* **Layer 4 (Transport/TCP) vs. Layer 7 (Application/HTTP) Routing**
* **HikariCP (Client Pool) vs. PgBouncer / RDS Proxy (Server Multiplexer)**
* **Transaction Pooling Mode**
* **Primary (Writes) vs. Read Replicas (Reads)**
* **Replication Lag & Read-Your-Own-Writes Consistency**
* **Multi-AZ High Availability & Automated Database Failover**
* **Stabilization Windows & Metric Flapping Mitigation**
