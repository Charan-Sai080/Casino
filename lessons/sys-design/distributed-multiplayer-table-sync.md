# Distributed Multiplayer Table Synchronization Architecture

> **Synchronizing Real-Time Table Game States (Blackjack, Roulette, Crash) Across Multi-Pod Kubernetes Clusters with WebSockets and Redis Pub/Sub.**

---

## 1. Problem Statement & User Experience Objectives

### 1.1 The User-Facing Failure Modes in Naive Multiplayer Designs
In real-time multiplayer casino games (Multi-Seat Blackjack, Multiplayer Roulette, Live Crash, Texas Hold'em), multiple human players share a single game state. In a modern horizontally-scaled cloud deployment, different players sit behind a load balancer and connect to **different application server instances (pods)**:

```
[ Player 1 (New York) ] ──► Connects to ──► [ Pod A (K8s) ]
[ Player 2 (London)   ] ──► Connects to ──► [ Pod B (K8s) ]
```

#### What Goes Wrong in Naive Architectures:
1. **The Phantom Action & State Desynchronization**: Player 1 hits on a Blackjack 16 on Pod A. Pod A mutates its local in-memory table object. Pod B is completely unaware of Player 1's hit. When the dealer deals a 5, Pod B shows the card dealt to Player 2 instead of Player 1! The table state diverges across players, destroying the integrity of the game.
2. **Countdown Timer Drift & Late Bet Exploits**: The table allows a 15-second betting window. Due to local CPU clock drift or NTP jitter between Pod A and Pod B, Pod A's countdown timer expires 800ms later than Pod B's. A malicious player connected to Pod A places a late bet after the physical roulette ball has already dropped into the wheel on Pod B's live stream.
3. **The Mobile Disconnect Ghosting**: A player on a commuter train passes through a tunnel. Their 5G connection drops for 4 seconds. When the connection re-establishes, the client has missed three critical WebSocket messages (`BETS_CLOSED`, `CARD_DEALT`, `PLAYER_TURN`). The client's UI freezes, waiting indefinitely for an event that already passed, and the player is auto-folded without understanding why.
4. **Race Conditions on the Single Remaining Seat**: Table 4 has exactly one open seat. Player 1 (on Pod A) and Player 2 (on Pod B) click "Sit" at the exact same millisecond. If pods manage seats locally or without atomic distributed coordination, both players are rendered in Seat 3.

### 1.2 User Experience (UX) Objectives
* **Sub-30ms Peer-to-Peer State Synchronization**: When the dealer deals a card or a player makes a move, all players at the table must see the card animate simultaneously.
* **Deterministic Server-Authoritative Clock**: Betting timers must be synchronized to a single backend authoritative epoch with server-timestamped countdowns.
* **Zero-Friction Reconnect Catchup**: If a player's Wi-Fi drops and reconnects within 30 seconds, the client must seamlessly fetch missed delta events and fast-forward the UI to the exact live state without requiring a full page refresh.
* **Resilient Table Leadership**: If the backend server managing Table 4 crashes mid-round, another server must assume table authority and resume the round with zero lost bets.

### 1.3 Scale Considerations
* **Concurrency**: 5,000 active tables running concurrently, each broadcasting 10–20 state events per second.
* **Connection Density**: 50,000 persistent, full-duplex WebSocket connections multiplexed across backend pods.
* **Network Volatility**: Continuous mobile Wi-Fi $\leftrightarrow$ Cellular handovers with 100ms–2000ms latency spikes.

---

## 2. Architectural Blueprint & Component Interaction

To achieve distributed table synchronization without relying on fragile sticky sessions, CasinoCore deploys a **Server-Authoritative State Engine** connected by a **Redis Pub/Sub Message Backplane** and **Redis Streams Event Sourcing**.

### 2.1 Distributed Architecture Diagram

```
[ Player 1 (Browser) ]                  [ Player 2 (Mobile) ]
         │                                       │
         │ WSS: /ws/table/tbl_99                 │ WSS: /ws/table/tbl_99
         ▼                                       ▼
┌─────────────────────────┐             ┌─────────────────────────┐
│     Gateway / Pod A     │             │     Gateway / Pod B     │
│ (Terminates WS conn 1)  │             │ (Terminates WS conn 2)  │
└────────────┬────────────┘             └────────────┬────────────┘
             │                                       │
             │ Action: BET_PLACED                    │ Action: HIT
             ▼                                       ▼
┌─────────────────────────────────────────────────────────────────┐
│                      Table State Authority                      │
│        (Pod A holds Redis Distributed Table Lease for tbl_99)   │
└────────────────────────────────┬────────────────────────────────┘
                                 │
                   1. Mutate In-Memory Statechart
                   2. Append Delta to Redis Stream (XADD)
                   3. Publish to Redis Pub/Sub Channel
                                 │
                                 ▼
┌─────────────────────────────────────────────────────────────────┐
│                 In-Memory Coordination Tier                     │
│ ┌─────────────────────────────┐   ┌───────────────────────────┐ │
│ │  Redis Stream:              │   │  Redis Pub/Sub Channel:   │ │
│ │  stream:table:tbl_99        │   │  pubsub:table:tbl_99      │ │
│ │  (Persistent Event Deltas)  │   │  (Ephemeral Real-Time Bus)│ │
│ └──────────────┬──────────────┘   └─────────────┬─────────────┘ │
└────────────────┼────────────────────────────────┼───────────────┘
                 │                                │
                 │ Catchup Deltas                 │ Instant Broadcast
                 │ on Reconnect                   │ to All Pods
                 │                                │
                 │                 ┌──────────────┴──────────────┐
                 │                 ▼                             ▼
                 │      [ Pod A Inbound Listener ]    [ Pod B Inbound Listener ]
                 │                 │                             │
                 │                 ▼ Push Frame                  ▼ Push Frame
                 │      [ Player 1 Screen ]           [ Player 2 Screen ]
                 │      ("Player 2: HIT (7 of Spades)")
                 │
                 ▼
┌─────────────────────────────────────────────────────────────────┐
│              Persistence Tier (PostgreSQL Primary)              │
│ - Final Round Resolution & Financial Settlement (At End of Round)│
└─────────────────────────────────────────────────────────────────┘
```

### 2.2 Step-by-Step Lifecycle of a Multiplayer Table Action

1. **Connection & Channel Subscription**:
   - Player 1 connects to Pod A via WebSocket. Pod A registers Player 1's local WebSocket session in memory: `tableSessionMap.get("tbl_99").add(session1)`.
   - Pod A subscribes to the Redis Pub/Sub channel: `SUBSCRIBE pubsub:table:tbl_99`.
2. **Player Action Ingress**:
   - Player 1 sends a binary/JSON WebSocket frame: `{ action: "PLACE_BET", seat: 2, amount: 50.00 }`.
3. **Server-Authoritative Validation**:
   - The authoritative table manager validates: Is the table in `BETTING_OPEN` state? Does Player 1 have sufficient wallet balance?
   - The table manager executes an atomic Redis debit and advances the in-memory statechart.
4. **Event Sourcing & Sequence Assignment**:
   - The table manager generates a monotonically incrementing sequence number: `seq_id = 412`.
   - The event is appended to a Redis Stream:
     ```redis
     XADD stream:table:tbl_99 * seq 412 type "BET_PLACED" seat 2 amount 50.00
     ```
5. **Real-Time Redis Backplane Fan-Out**:
   - The table manager publishes the event to the Redis Pub/Sub channel:
     ```redis
     PUBLISH pubsub:table:tbl_99 '{"seq": 412, "type": "BET_PLACED", "seat": 2, "amount": 50.00}'
     ```
6. **Local WebSocket Push**:
   - Both Pod A and Pod B receive the Pub/Sub message within $< 1\text{ ms}$.
   - Pod A pushes the frame down Player 1's socket; Pod B pushes the frame down Player 2's socket.
   - Both players see Player 1's chips move to Seat 2 simultaneously.

---

## 3. Deep-Dive Technology Mechanics (How Tech X Solves Problem Y)

### 3.1 The Table State Machine (Statechart Pattern)

Multiplayer tables must never accept out-of-phase actions (e.g., placing a bet while cards are being dealt). CasinoCore enforces a strict, deterministic state machine:

```
        ┌──────────────────────────────────────────────────────┐
        │                                                      │
        ▼                                                      │
┌─────────────────┐       Timer Expired       ┌────────────────┴─┐
│  BETTING_OPEN   │ ────────────────────────► │   BETS_CLOSED    │
└─────────────────┘                           └────────┬─────────┘
        │                                              │
        │ Atomic Validation                            │ Deal Initial Cards
        ▼                                              ▼
┌─────────────────┐                           ┌──────────────────┐
│  PROCESS_BETS   │                           │ PLAYER_TURNS     │
│  (Wallet Hold)  │                           │ (Hit/Stand/Wait) │
└─────────────────┘                           └────────┬─────────┘
                                                       │
                                                       │ Dealer Resolves Hand
                                                       ▼
                                              ┌──────────────────┐
                                              │  ROUND_RESOLVED  │
                                              │  (Payout/Settle) │
                                              └──────────────────┘
```

#### Invariant Enforcement:
* During `BETS_CLOSED`, any incoming `PLACE_BET` message is rejected at the Netty frame decoder level with error code `ROUND_LOCKED`, before allocating any memory or database objects.
* Each state transition carries a `server_timestamp_ms` to synchronize client-side progress bars.

---

### 3.2 WebSocket RFC 6455 & Netty Heartbeat Mechanics

HTTP REST polling requires opening new TCP handshakes and incurs 800+ bytes of HTTP header overhead per poll. WebSockets provide a **single, persistent, full-duplex TCP connection** with frame headers as small as **2 bytes**.

#### WebSocket Frame Anatomy (RFC 6455)
```
 0                   1                   2                   3
 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1
+-+-+-+-+-------+-+-------------+-------------------------------+
|F|R|R|R| opcode|M| Payload len |    Extended payload length    |
|I|S|S|S|  (4)  |A|     (7)     |             (16/64)           |
|N|V|V|V|       |S|             |   (if payload len==126/127)   |
| |1|2|3|       |K|             |                               |
+-+-+-+-+-------+-+-------------+ - - - - - - - - - - - - - - - +
|     Masking-key (if MASK set) (32 bits, client to server)     |
+---------------------------------------------------------------+
|                       Payload Data                            |
+---------------------------------------------------------------+
```

#### Dead Socket Detection (Ping/Pong Heartbeats)
A cellular carrier may terminate an idle TCP socket silently without sending a TCP `FIN` packet (a "half-open socket"). The server believes the user is connected, but messages disappear into the void.

CasinoCore configures Spring Boot / Netty with an active heartbeat protocol:
1. Every **10 seconds**, the server transmits a WebSocket `Ping` frame (Opcode `0x9`).
2. The browser automatically responds with a `Pong` frame (Opcode `0xA`) at the network layer.
3. If no `Pong` is received within **5 seconds**, the server forcibly terminates the socket (`session.close()`), cleans up memory, and broadcasts a `PLAYER_DISCONNECTED` event.

---

### 3.3 Redis Pub/Sub Backplane & Event Catchup via Redis Streams

Why combine Redis Pub/Sub with Redis Streams?
* **Redis Pub/Sub** is **fire-and-forget**. It does not store messages in memory. It offers ultra-low latency ($< 0.5\text{ ms}$), ideal for 99.9% of active real-time broadcasts.
* However, if Player 2 disconnects for 2 seconds, Redis Pub/Sub drops those messages.
* **Redis Streams (`XADD`)** provides a high-performance, disk-buffered append-only log. The server keeps the last 50 events per table (`MAXLEN ~ 50`), allowing reconnecting clients to replay missed deltas.

#### Spring Boot Redis Pub/Sub Listener Implementation
```java
package com.casino.core.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

@Component
public class DistributedTableMessageSubscriber implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(DistributedTableMessageSubscriber.class);
    private final ObjectMapper objectMapper = new ObjectMapper();

    // Map: tableId -> Set of local WebSocket sessions connected to this pod
    private final Map<String, CopyOnWriteArraySet<WebSocketSession>> localTableSessions = new ConcurrentHashMap<>();

    public void registerSession(String tableId, WebSocketSession session) {
        localTableSessions.computeIfAbsent(tableId, k -> new CopyOnWriteArraySet<>()).add(session);
    }

    public void unregisterSession(String tableId, WebSocketSession session) {
        CopyOnWriteArraySet<WebSocketSession> sessions = localTableSessions.get(tableId);
        if (sessions != null) {
            sessions.remove(session);
            if (sessions.isEmpty()) {
                localTableSessions.remove(tableId);
            }
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            String channel = new String(message.getChannel());
            String payload = new String(message.getBody());

            // Extract tableId from channel format: "pubsub:table:{tableId}"
            String tableId = channel.substring(channel.lastIndexOf(":") + 1);

            CopyOnWriteArraySet<WebSocketSession> sessions = localTableSessions.get(tableId);
            if (sessions != null && !sessions.isEmpty()) {
                TextMessage textMessage = new TextMessage(payload);
                for (WebSocketSession session : sessions) {
                    if (session.isOpen()) {
                        session.sendMessage(textMessage);
                    }
                }
            }
        } catch (IOException ex) {
            log.error("Failed to dispatch WebSocket frame to local sessions", ex);
        }
    }
}
```

---

## 4. Edge Cases, Failure Modes & Self-Healing

### 4.1 Client Reconnection & Delta Catchup Protocol
* **The Failure**: Player 2 switches from home Wi-Fi to 5G. The socket disconnects while the dealer is dealing cards. The client misses events with sequence numbers `seq_id = 413` and `414`.
* **The Self-Healing Mechanism**:
  1. The client reconnects and transmits a handshake message containing the last seen sequence ID:
     ```json
     { "action": "RESUME_SESSION", "tableId": "tbl_99", "lastSeenSeq": 412 }
     ```
  2. The server queries the Redis Stream for that specific table:
     ```redis
     XRANGE stream:table:tbl_99 (412 + 1) +
     ```
  3. If the missed events exist in the stream (within the 50-event buffer), the server immediately streams events `413` and `414` down the socket.
  4. The client's JavaScript state store plays the missed animations in rapid succession. The player experiences seamless continuity without reloading the webpage.
  5. If the client was offline for too long ($> 5\text{ minutes}$), the server transmits a full table snapshot (`FULL_SYNC`) containing the complete active game state.

### 4.2 Pod Crash Holding Authoritative Table Lease
* **The Failure**: Pod A is the designated leader executing the round timer and dealing cards for Table 99. Pod A's JVM experiences an unrecoverable OutOfMemoryError or hardware failure.
* **The Self-Healing Mechanism (Distributed Lease via Redlock)**:
  1. Table leadership is governed by a Redis lease key with a 5-second TTL:
     ```redis
     SET lock:table:leader:tbl_99 "pod-A" NX PX 5000
     ```
  2. Pod A renews this lease every 2 seconds via a heartbeat cron.
  3. When Pod A dies, the lease key automatically expires after 5,000 milliseconds.
  4. Pod B, which also has connected players for Table 99, detects the absent lease and executes `SET NX PX 5000` to claim leadership.
  5. Pod B reads the latest table state from Redis Hash `state:table:tbl_99`, reads the last event from `stream:table:tbl_99`, and resumes the game clock from where Pod A left off. Not a single bet is lost.

### 4.3 Concurrent Seat Acquisition Collision
* **The Failure**: Two players on different pods attempt to claim Seat 4 at the exact same millisecond.
* **The Solution**: 
  Seat allocation is executed via an atomic Redis Lua script:
  ```lua
  -- KEYS[1]: 'table:tbl_99:seats'
  -- ARGV[1]: seatNumber (e.g., '4')
  -- ARGV[2]: userId (e.g., 'usr_101')
  if redis.call("HEXISTS", KEYS[1], ARGV[1]) == 1 then
      return 0 -- Seat already taken!
  else
      redis.call("HSET", KEYS[1], ARGV[1], ARGV[2])
      return 1 -- Seat successfully claimed!
  end
  ```
  Even if requests hit Pod A and Pod B simultaneously, Redis's single-threaded event loop serializes the execution. One player receives `1` (Seat Acquired) and the other receives `0` (Seat Occupied - choose another seat).

---

## 5. System Design Interview Guide

### 5.1 How to Pitch and Defend This Architecture
When an interviewer asks: *"How do you design a real-time multiplayer casino table game that scales across multiple application instances?"*, present the **Decoupled Gateway & Pub/Sub Mesh Pattern**:

1. **Reject Sticky Sessions First**: Explain that while sticky sessions (routing a table's players to the same pod) seem simple, they create severe hot-spotting (one VIP table crashes a pod), make rolling zero-downtime Kubernetes deployments impossible, and fail when players join from different geographic regions.
2. **Defend the Redis Pub/Sub Backplane**: Explain how any player can connect to any pod. The pods act as stateless WebSocket termination gateways, while Redis acts as the centralized high-speed pub/sub message bus.
3. **Detail the Single-Leader Authority Pattern**: Explain why table state cannot be written to by multiple pods concurrently. Defend using Redis distributed leases (`SET NX PX`) so that exactly one pod manages game round progression for a given table at any given second.
4. **Highlight Resilient Reconnection**: Explain event sequencing (`seq_id`) with Redis Streams (`XRANGE`) to prove you understand real-world mobile network instability.

### 5.2 Critical Engineering Trade-offs

| Architectural Decision | Alternative Considered | Why CasinoCore Chose This Approach | Trade-off Accepted |
| :--- | :--- | :--- | :--- |
| **Stateless Pods + Redis Pub/Sub** | Sticky Sessions (Table $\to$ Pod) | Allows zero-downtime rolling deploys; prevents single hot tables from overloading a server. | Higher network hop count (WS $\to$ Redis $\to$ WS) adding ~1ms of latency. |
| **WebSockets (Full-Duplex)** | Server-Sent Events (SSE) + HTTP POST | True bidirectional full-duplex TCP framing; sub-millisecond client action transmission. | State management complexity; requires active ping/pong heartbeat daemons. |
| **Redis Streams for Deltas** | Database Event Polling | Microsecond retrieval of missed events on reconnect without hitting disk. | Memory limits: Streams must be trimmed using `MAXLEN ~ 50` to prevent RAM leaks. |

### 5.3 Key Metrics & SLIs/SLOs to Defend

* **Inter-Player Broadcast Latency (SLO: p99 < 30ms)**: Measured from Player A action receipt to Player B WebSocket frame transmission.
* **WebSocket Connection Stability (SLO: 99.9%)**: Monitored via percentage of sessions terminated cleanly vs unexpected socket drops.
* **Reconnect Delta Recovery Success Rate (> 98%)**: Percentage of reconnected players who successfully resume via stream deltas without requiring a full table re-render.
* **Table Leader Failover Time (< 5,500ms)**: Time taken for a secondary pod to detect a crashed table leader and resume the round countdown.
