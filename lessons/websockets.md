# Real-Time Full-Duplex WebSockets & Multi-Node Scaling

## 1. Introduction
### What is this tool/concept?
**WebSockets (RFC 6455)** is an internet protocol providing full-duplex, bidirectional, persistent communication channels over a single TCP connection. Unlike HTTP's request-response lifecycle where the client must initiate every interaction, WebSockets allow either the server or the client to transmit data frames at any time with minimal header overhead (typically 2 to 10 bytes per frame, compared to thousands of bytes of HTTP headers).

### A simple, intuitive analogy for how it works
Imagine sending messages between two people:
* **HTTP Short Polling**: You hire a courier who runs to a post office box every 500 milliseconds, knocks on the door, and asks: *"Is there a new letter?"* The clerk says *"No"*. The courier runs back, rests for 500ms, and runs back again. 99% of trips are wasted energy, consuming road bandwidth and burning postage fees.
* **Server-Sent Events (SSE)**: A one-way FM radio broadcast. The DJ in the studio can talk to you non-stop, but you cannot talk back into the radio; you need to dial a separate phone line (a new HTTP request) to speak.
* **WebSocket**: An open telephone call. You pick up the receiver, dial once (the HTTP 101 Upgrade Handshake), the connection connects, and neither party hangs up. Either side can speak the instant something happens. There is zero dial-up delay for subsequent sentences.

### Where does it fit in the modern tech stack?
WebSockets form the backbone of CasinoCore's interactive gaming layer:
* **Client / UI Layer**: Mobile apps and web browsers open a persistent WebSocket to stream live crash-multiplier ticks, roulette ball updates, and instant bet notifications.
* **Spring Boot (WebSocket / STOMP Engine)**: Manages socket lifecycle, connection authentication, frame encoding/decoding, and channel subscriptions.
* **Distributed Backplane (Redis Pub/Sub)**: Synchronizes real-time game broadcasts across horizontally scaled application servers.

```
[ Browser / Player A ]             [ Browser / Player B ]
          │                                  │
   (WebSocket TCP)                    (WebSocket TCP)
          ▼                                  ▼
[ Spring Boot Pod 1 ]              [ Spring Boot Pod 2 ]
          │                                  │
          └───────────► [ Redis Pub/Sub ] ◄──┘
                             Channel:
                       "games:crash:ticks"
```

---

## 2. Why We Use It
### What problem does this solve?
1. **Low-Latency Game State Synchronization**: In games like Crash or Live Roulette, multiplier values update every 50 to 100 milliseconds. HTTP polling generates unacceptable network latency, packet congestion, and server CPU saturation.
2. **Bandwidth Overhead**: Standard HTTP requests carry 500–2,000 bytes of headers (cookies, user-agents, accept-headers). Streaming 20 ticks per second per player over HTTP would transmit megabytes of redundant metadata per minute. WebSockets frame payloads with just 2 to 6 bytes of framing overhead.
3. **Instant Server-to-Client Push**: The server needs to immediately notify a player when another player places a high-roller bet or when the round ends, without waiting for the client to poll.

### What did engineers do before this existed?
* **Short Polling**: Client executed `setInterval(() => fetch('/api/game'), 1000)`. Drained client battery, saturated server thread pools, and introduced 1-second lag.
* **Long Polling (Comet / BOSH)**: Client sent an HTTP request that the server held open until new data became available. Once data arrived, the response finished, closing the socket, requiring the client to immediately issue a new HTTP request. This incurred recurring TCP 3-way handshakes and TLS renegotiation overhead.
* **Adobe Flash / Java Applet Sockets**: Used browser plugins to open raw TCP sockets—plagued with severe security vulnerabilities, battery drain, and lack of mobile device support.

### What are the primary benefits for a business or engineering team?
* **Sub-50ms Global Event Latency**: Players experience real-time animations synchronized across the globe.
* **Dramatic Server Cost Reduction**: A single server can sustain 50,000 idle persistent WebSocket connections with minimal CPU overhead, whereas 50,000 concurrent HTTP polling loops would overwhelm thread pools.
* **Bidirectional Interaction**: Clients send game actions (e.g. "Cash Out Now") and receive confirmations over the exact same low-latency connection.

---

## 3. How It Works Internally
### High-level architecture (core engine, protocols, data structures)
The WebSocket protocol lifecycle consists of two distinct stages:
1. **The HTTP Upgrade Handshake**: Initiated by the client over standard port 80 (HTTP) or 443 (HTTPS).
2. **Full-Duplex Framing Mode**: The underlying TCP socket remains open, switching from HTTP parsing to binary frame decoding.

#### The RFC 6455 Upgrade Handshake
The client initiates a standard HTTP GET with specific headers:
```http
GET /ws/game HTTP/1.1
Host: casinocore.io
Upgrade: websocket
Connection: Upgrade
Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==
Sec-WebSocket-Version: 13
```
The server validates the request, computes an SHA-1 hash of `Sec-WebSocket-Key` concatenated with a standardized GUID string (`258EAFA5-E914-47DA-95CA-C5AB0DC85B11`), Base64-encodes it, and responds with `HTTP 101 Switching Protocols`:
```http
HTTP/1.1 101 Switching Protocols
Upgrade: websocket
Connection: Upgrade
Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=
```
From this point forward, the connection stops speaking HTTP and switches to the WebSocket framing protocol.

#### WebSocket Frame Structure
```
 0                   1                   2                   3
 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1
+-+-+-+-+-------+-+-------------+-------------------------------+
|F|R|R|R| opcode|M| Payload len |    Extended payload length    |
|I|S|S|S|  (4)  |A|     (7)     |             (16/64)           |
|N|V|V|V|       |S|             |   (if payload len==126/127)   |
| |1|2|3|       |K|             |                               |
+-+-+-+-+-------+-+-------------+ - - - - - - - - - - - - - - - +
|     Extended payload length continued, if payload len == 127  |
+ - - - - - - - - - - - - - - - +-------------------------------+
|                               |Masking-key, if MASK set to 1  |
+-------------------------------+-------------------------------+
| Masking-key (continued)       |          Payload Data         |
+-------------------------------- - - - - - - - - - - - - - - - +
:                     Payload Data continued ...                :
+---------------------------------------------------------------+
```
* **FIN (1 bit)**: Indicates if this is the final fragment of a message.
* **Opcode (4 bits)**: Identifies frame type:
  * `0x1`: Text frame (UTF-8)
  * `0x2`: Binary frame
  * `0x8`: Connection Close
  * `0x9`: Ping
  * `0xA`: Pong
* **MASK (1 bit)**: Client-to-server frames **must** be masked with a 4-byte random key to prevent cache-poisoning attacks on intermediary HTTP proxy servers. Server-to-client frames are not masked.

### Key concepts and vocabulary
* **STOMP (Simple Text Oriented Messaging Protocol)**: An application-level framing protocol (similar to HTTP over TCP) frequently layered on top of WebSockets in Spring Boot. It introduces `CONNECT`, `SUBSCRIBE`, `SEND`, and `MESSAGE` frames with topics (e.g. `/topic/crash-game`).
* **Heartbeat / Ping-Pong Keepalive**: Intermediate firewalls, cloud NAT gateways, and load balancers terminate idle TCP connections after 30–60 seconds of inactivity. Periodic ping-pong frames prevent idle timeouts and detect dead client sockets.
* **Backpressure**: If a client has a poor 3G connection and the server produces 60 game messages per second, the server's TCP send buffer saturates. The server must handle backpressure by dropping non-critical frames or disconnecting stalled clients to avoid JVM Out-Of-Memory (OOM) errors.

### Underlying OS, network, or engine mechanics it relies on
* **TCP Socket State & File Descriptors**: Every open WebSocket connection consumes one OS file descriptor (`FD`). On Linux, system administrators must increase `ulimit -n` and tune `sysctl` (`fs.file-max`, `net.ipv4.ip_local_port_range`) to support tens of thousands of concurrent connections.
* **Kernel Socket Buffers (`SO_RCVBUF`, `SO_SNDBUF`)**: The OS allocates send and receive buffers per socket (typically 4KB to 64KB each). 100,000 active connections with 32KB buffers consume ~3.2 GB of kernel RAM just for network buffers before any Java object allocation.

---

## 4. Real-Life Scenarios & Behaviors
### Scenario A: Local Development
* **Spring Boot Configuration (STOMP over WebSocket)**:
```java
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        // Enable in-memory broker for subscriptions
        config.enableSimpleBroker("/topic", "/queue");
        config.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws/casino")
                .setAllowedOriginPatterns("*")
                .withSockJS(); // Fallback for restrictive proxies
    }
}
```
* **Testing locally with Node.js / wscat**:
```bash
npx wscat -c ws://localhost:8080/ws/casino
```

### Scenario B: CI/CD & Testing
* **Integration Testing with Spring WebSocket Test Client**:
```java
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WebSocketIntegrationTest {

    @LocalServerPort
    private int port;

    private WebSocketStompClient stompClient;

    @BeforeEach
    void setup() {
        stompClient = new WebSocketStompClient(new StandardWebSocketClient());
        stompClient.setMessageConverter(new MappingJackson2MessageConverter());
    }

    @Test
    void testReceiveGameMultiplierTick() throws Exception {
        BlockingQueue<GameTickDto> blockingQueue = new LinkedBlockingDeque<>();

        StompSession session = stompClient.connectAsync(
                "ws://localhost:" + port + "/ws/casino",
                new StompSessionHandlerAdapter() {}
        ).get(3, TimeUnit.SECONDS);

        session.subscribe("/topic/crash", new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return GameTickDto.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                blockingQueue.add((GameTickDto) payload);
            }
        });

        GameTickDto tick = blockingQueue.poll(5, TimeUnit.SECONDS);
        assertNotNull(tick);
        assertTrue(tick.getMultiplier() >= 1.0);
    }
}
```

### Scenario C: Production Scale
* **The Multi-Pod Problem & Redis Pub/Sub Backplane**:
  In a production cluster with Pod 1 and Pod 2 behind an AWS Application Load Balancer:
  * Player Alice is connected to Pod 1.
  * Player Bob is connected to Pod 2.
  * The Crash game engine resolves the round on Pod 1.
  * *Problem*: Pod 1 only has Alice's TCP socket. It cannot directly push to Bob's socket on Pod 2!
  * *Solution*: Pod 1 publishes the event to Redis Pub/Sub: `PUBLISH games:crash:resolved {...}`. Both Pod 1 and Pod 2 subscribe to this channel. When Pod 2 receives the Redis message, it broadcasts the payload over its local WebSocket connections to Bob.

```java
@Service
public class RedisGameEventListener {

    @Autowired
    private SimpMessagingTemplate messagingTemplate;

    public void onMessage(String channel, String message) {
        // Forward event to local WebSocket subscribers on this node
        messagingTemplate.convertAndSend("/topic/crash", message);
    }
}
```

### Scenario D: Failure & Recovery
* **Network Interruption & Socket Drops**:
  When a player enters a tunnel or switches from Wi-Fi to cellular, the TCP connection drops silently without sending a `FIN` packet.
  * *Detection*: The server's ping-pong mechanism triggers after missing 3 consecutive heartbeats (e.g. 30 seconds), closing the zombie socket and reclaiming kernel buffers.
  * *Reconnection*: The client client-side library (SockJS or native reconnect loop) detects the closed socket, triggers exponential backoff reconnects, and passes an authentication token to restore active session state.
* **Thundering Herd on Reconnection**:
  If a server restarts, 20,000 clients disconnect and attempt to reconnect at the exact same millisecond. 
  * *Mitigation*: Clients must add **jitter** (randomized delays: `retryDelay = baseDelay * 2^attempt + random(0, 1000)ms`) to spread the reconnection load.

---

## 5. Interview Cheat Sheet
### Top 3 questions recruiters/senior engineers ask about this topic

#### 1. What are the key differences between Short Polling, Long Polling, Server-Sent Events (SSE), and WebSockets?
*Model Answer*:
"Short Polling makes repetitive HTTP requests on a timer, wasting massive bandwidth on redundant headers and server CPU cycles. Long Polling holds an HTTP request open until data is ready, but must tear down and re-establish the connection for every message, incurring TCP/TLS handshake overhead. Server-Sent Events (SSE) provides a persistent, unidirectional HTTP stream from server to client with automatic reconnection, which is great for read-only streams but cannot accept client messages on that same connection. WebSockets provide a true full-duplex, bidirectional TCP connection established via an HTTP 101 Upgrade handshake, enabling both parties to send framed binary or text data at any time with minimal 2-10 byte framing overhead."

#### 2. How do you scale WebSockets horizontally across multiple microservice pods?
*Model Answer*:
"WebSockets are inherently stateful because the client's TCP connection is tied to a specific physical pod's file descriptor. In a multi-node architecture behind a load balancer, Pod A cannot directly write to a socket owned by Pod B. To scale horizontally, we introduce a distributed message backplane such as **Redis Pub/Sub**, **RabbitMQ**, or **Kafka**. When an event occurs on any node, it publishes the event to the broker. Every application pod subscribes to the broker topics and re-broadcasts the event to its locally attached WebSocket client sessions."

#### 3. Why are client-to-server WebSocket frames masked with a 4-byte key according to RFC 6455?
*Model Answer*:
"Masking is an internet security measure designed to protect non-upgraded intermediary HTTP proxy servers and cache devices from cache-poisoning attacks. Without masking, a malicious website could craft a predictable binary WebSocket payload resembling an HTTP request (like a `GET /admin.js`), tricking an unsuspecting proxy into caching malicious content and serving it to other users. The 4-byte random XOR mask scrambles the frame over the wire, guaranteeing that intermediate proxies cannot misinterpret the payload as an HTTP command. Server-to-client frames do not require masking because clients do not poison downstream caches."

### Keywords you must mention in an interview
* **HTTP 101 Switching Protocols & Upgrade Handshake**
* **Full-Duplex vs Half-Duplex vs Polling vs SSE**
* **RFC 6455 Framing & Client-to-Server Masking Key (XOR)**
* **Redis Pub/Sub Message Backplane**
* **STOMP Protocol (`CONNECT`, `SUBSCRIBE`, `SEND`)**
* **Ping / Pong Heartbeats & Zombie Connection Pruning**
* **OS File Descriptors (`ulimit -n`) & Kernel Buffer Allocation**
* **Reconnection Jitter & Thundering Herd Prevention**
