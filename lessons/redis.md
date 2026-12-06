# Redis Internals, Data Structures & Distributed Coordination

## 1. Introduction
### What is this tool/concept?
**Redis** (Remote Dictionary Server) is an open-source, ultra-low-latency, in-memory data structure store used as a distributed cache, message broker, distributed lock manager, and streaming engine. Unlike conventional databases that fetch blocks from disk into memory, Redis keeps all primary datasets directly in RAM, achieving sub-millisecond response times ($\approx 100\mu\text{s}$ - $1\text{ms}$) while providing optional asynchronous disk persistence via RDB snapshots and AOF (Append-Only File) logs.

### A simple, intuitive analogy for how it works
Imagine a professional chef in a Michelin-star kitchen:
* **PostgreSQL (The Warehouse Archive)**: Downstairs in the basement vault, organized in heavy steel filing cabinets with strict locks, safety protocols, and paper audit books. Finding an ingredient or recording a sale takes a few seconds or minutes because of paperwork and physical walking.
* **Redis (The Chef's Countertop Prep Station)**: Right on the stainless steel table directly in front of the chef's hands. Salt, diced garlic, and tickets are within arm's reach. The chef works alone at this station with blisteringly fast hands (the single-threaded event loop), picking up one ticket at a time, instantly plating it, and handing it back. Nobody stands in line, and no time is lost opening vault doors.

### Where does it fit in the modern tech stack?
Redis sits between high-throughput client traffic and persistent disk-bound databases (PostgreSQL):
* **Session & Token Management**: Storing JWT revocation lists and ephemeral user login sessions.
* **Distributed Locking (`SET NX EX`)**: Preventing duplicate concurrent requests from modifying the same wallet or game state.
* **Real-Time Leaderboards (Sorted Sets `ZSET`)**: Tracking real-time top-winning players across the casino.
* **Rate Limiting (Token-Bucket & Sliding Window)**: Protecting endpoints from DDoS attacks or bot scraping.
* **Pub/Sub Backplane**: Broadcasting live game events (e.g. Roulette wheel spins) across multiple WebSocket server instances.

```
[ Clients / Mobile Apps ]
           │
           ▼
[ Spring Boot API Pods ]
     │               │
     │ (sub-ms)      │ (5-20ms)
     ▼               ▼
 [ Redis ]     [ PostgreSQL ]
(In-Memory)    (Persistent Disk)
 - ZSET: Leaderboard
 - STRING: Distributed Locks
 - HASH: Active Game State
 - PUB/SUB: Real-Time WS Backplane
```

---

## 2. Why We Use It
### What problem does this solve?
1. **Database Connection & I/O Saturation**: If 50,000 active players are checking live game odds or wallet balances 10 times a second, hitting PostgreSQL would generate 500,000 queries/sec, crashing connection pools and thrashing disk IOPS. Redis absorbs high-frequency read and coordination traffic in RAM.
2. **Distributed Concurrency Without Shared JVM Memory**: Multiple Spring Boot instances cannot coordinate using Java's `synchronized` or `ReentrantLock`. Redis provides atomic primitives across independent distributed nodes.
3. **Complex Sorted Computations**: Generating a casino "Top 100 Players by Profit This Hour" query in SQL requires an expensive table scan, sorting millions of rows (`ORDER BY profit DESC LIMIT 100`). Redis Sorted Sets compute and update rankings in $O(\log(N))$ time upon every bet.

### What did engineers do before this existed?
* **Local In-Memory JVM Caching (Guava / Ehcache)**: Storing cache state in local server RAM. This led to cache inconsistency: Pod A had stale data while Pod B had fresh data, and restarting a server dropped the cache completely.
* **Memcached**: Provided basic key-value caching, but lacked rich data structures (no Sets, Sorted Sets, Hashes, or Streams), required client-side sorting, and had no native atomic locking primitives or persistence.

### What are the primary benefits for a business or engineering team?
* **Extreme Low Latency**: 99th percentile response latencies under 1 millisecond.
* **Atomic Primitive Execution**: Eliminates race conditions for counters, locks, and rate limits without complex application-level lock orchestration.
* **Versatile Domain Modeling**: Native support for Strings, Hashes, Lists, Sets, and Sorted Sets simplifies business feature development.

---

## 3. How It Works Internally
### High-level architecture (core engine, protocols, data structures)
At its core, Redis runs a **Single-Threaded Event Loop** based on I/O multiplexing:

```
[ OS Network Sockets (Clients 1..N) ]
                │
                ▼
      [ epoll / kqueue ]  <── I/O Multiplexer
                │
                ▼
     [ File Event Dispatcher ]
                │
     ┌──────────┴──────────┐
     ▼                     ▼
[ Read Handler ]    [ Write Handler ]
     │                     │
     └──────────┬──────────┘
                ▼
  [ Single Execution Engine ]  <── Executes commands sequentially (No mutexes needed!)
                │
         [ Memory Store ]
```

* **I/O Multiplexing (`epoll` on Linux, `kqueue` on macOS)**: Allows a single thread to monitor tens of thousands of active socket connections simultaneously without blocking or spawning new threads.
* **Why Single-Threaded?**: Redis avoids CPU context-switching overhead, thread synchronization locks, and race conditions. Because all operations run in RAM, the bottleneck is network bandwidth and memory speed, not CPU compute. *(Note: Since Redis 6.0, threaded I/O is used for reading/writing network socket buffers, but command execution remains single-threaded).*

### Core Data Structures Deep Dive
1. **Strings (`SDS` - Simple Dynamic Strings)**:
   * Binary-safe string with pre-allocated buffer and $O(1)$ length lookup (unlike C null-terminated strings). Used for caching, counters (`INCR`), and distributed locks (`SET key val NX EX 60`).
2. **Hashes**:
   * Encodes key-value pairs representing an object (e.g. `user:101 -> {name: 'Alice', vip_tier: 'Gold', balance: '500'}`).
   * Under the hood: Uses a memory-compact `listpack` (or `ziplist`) for small hashes, upgrading automatically to an open-addressing / chained hash table (`dict`) as size grows.
3. **Sorted Sets (`ZSET`)**:
   * Stores unique members ordered by a floating-point `score`.
   * Under the hood: Uses a dual data structure: a **Hash Table** ($O(1)$ member-to-score lookup) plus a **Skip List** ($O(\log N)$ range insertion, rank lookup, and updates).
4. **Sets**:
   * Unordered unique collections. Used for tracking active online player IDs or IP blacklists. Implemented using integer sets (`intset`) or hash tables.

#### Skip List Visualization for Sorted Sets (`ZSET`)
```
Level 3:  [Header] ──────────────────────────► [Score: 500] ──────────────────────► NIL
Level 2:  [Header] ──────────► [Score: 250] ──► [Score: 500] ──► [Score: 750] ────► NIL
Level 1:  [Header] ──► [100] ──► [Score: 250] ──► [Score: 500] ──► [Score: 750] ────► NIL
                      (Player C)  (Player A)     (Player D)     (Player B)
```

### Key Distributed Patterns
#### 1. Distributed Locking (`SET NX EX`)
To acquire an atomic lock for a player's wallet:
```bash
SET lock:wallet:user_101 "random_token_uuid" NX EX 10
```
* `NX`: Only set the key if it does NOT already exist.
* `EX 10`: Expire in 10 seconds to prevent deadlocks if the node dies.
* **Safe Release via Lua Script**: To avoid releasing another process's lock if your work took longer than the TTL:
```lua
if redis.call("get", KEYS[1]) == ARGV[1] then
    return redis.call("del", KEYS[1])
else
    return 0
end
```
* **Redlock Algorithm**: For multi-master setups, Redlock acquires the lock across $N/2 + 1$ independent Redis master nodes with a synchronized timeout to tolerate single-node crashes.

#### 2. Token-Bucket Rate Limiter via Lua
To protect the Casino bet placement endpoint from bot spam (e.g., max 10 bets per second with burst capacity):
```lua
-- KEYS[1]: rate_limit:user_101
-- ARGV[1]: capacity (10)
-- ARGV[2]: refill_rate_per_sec (10)
-- ARGV[3]: now_timestamp_sec
local key = KEYS[1]
local capacity = tonumber(ARGV[1])
local refill_rate = tonumber(ARGV[2])
local now = tonumber(ARGV[3])

local data = redis.call("HMGET", key, "tokens", "last_updated")
local tokens = tonumber(data[1])
local last_updated = tonumber(data[2])

if not tokens then
    tokens = capacity
    last_updated = now
else
    local delta = math.max(0, now - last_updated)
    tokens = math.min(capacity, tokens + delta * refill_rate)
    last_updated = now
end

if tokens >= 1 then
    tokens = tokens - 1
    redis.call("HMSET", key, "tokens", tokens, "last_updated", last_updated)
    redis.call("EXPIRE", key, 60)
    return 1 -- Allowed
else
    return 0 -- Rate limited
end
```

---

## 4. Real-Life Scenarios & Behaviors
### Scenario A: Local Development
* **Docker Compose Setup**:
```yaml
services:
  redis:
    image: redis:7.2-alpine
    container_name: casinocore-redis
    ports:
      - "6379:6379"
    command: ["redis-server", "--appendonly", "yes", "--requirepass", "local_redis_secret"]
```
* **Monitoring & CLI Debugging**:
```bash
redis-cli -a local_redis_secret
> MONITOR                          # Stream every command processed by the server in real-time
> INFO memory                      # Check used memory, fragmentation ratio, allocator
> SLOWLOG GET 10                   # Retrieve the 10 slowest executing commands
```

### Scenario B: CI/CD & Testing
* **Testcontainers Integration with Spring Boot**:
```java
@Testcontainers
@SpringBootTest
class RedisLeaderboardIntegrationTest {

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7.2-alpine")
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", redis::getFirstMappedPort);
    }

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Test
    void testLeaderboardOrdering() {
        ZSetOperations<String, String> zset = redisTemplate.opsForZSet();
        zset.add("leaderboard:daily", "Player_Alice", 5000.0);
        zset.add("leaderboard:daily", "Player_Bob", 12500.0);
        zset.add("leaderboard:daily", "Player_Charlie", 8200.0);

        // Fetch top player (highest score)
        Set<String> topPlayer = zset.reverseRange("leaderboard:daily", 0, 0);
        assertEquals("Player_Bob", topPlayer.iterator().next());
    }
}
```

### Scenario C: Production Scale
* **Redis Cluster vs Sentinel**:
  * **Redis Sentinel**: Provides high-availability (automatic failover) for a single-master topology.
  * **Redis Cluster**: Provides horizontal scaling and sharding across 16,384 hash slots (`CRC16(key) % 16384`). Keys with hash tags (e.g. `{user_101}:balance` and `{user_101}:lock`) are guaranteed to map to the exact same hash slot, allowing multi-key Lua scripts.
* **Eviction Policies**:
  When memory reaches `maxmemory`, Redis applies an eviction policy:
  * `allkeys-lru` or `allkeys-lfu`: Evicts least-recently or least-frequently used keys.
  * `noeviction`: Returns errors on write operations when memory is full (critical for financial locks to prevent silent dropping of lock tokens).

### Scenario D: Failure & Recovery
* **Node Crash & Persistence Replay**:
  * **RDB (Redis Database Backup)**: Point-in-time binary snapshots saved to disk at intervals (e.g., every 5 minutes). Fast to restore, but risks losing the last few minutes of data.
  * **AOF (Append-Only File)**: Logs every write command sequentially. With `appendfsync everysec`, at most 1 second of data can be lost during an ungraceful OS crash.
  * Upon reboot, Redis parses the AOF file to reconstruct the in-memory dataset before opening its listening port.
* **Split-Brain Scenarios**:
  In a network partition, if a master is isolated but still accepting writes before Sentinel promotes a slave, un-replicated writes are lost when the old master rejoins as a replica. Mitigated using `min-replicas-to-write 1` and `min-replicas-max-lag 10`.

---

## 5. Interview Cheat Sheet
### Top 3 questions recruiters/senior engineers ask about this topic

#### 1. Why is Redis single-threaded, and how does it achieve high throughput (100k+ ops/sec)?
*Model Answer*:
"Redis is single-threaded for core command execution because its operations are in-memory (RAM access takes nanoseconds), making CPU computation rarely the bottleneck. By avoiding multi-threading, Redis completely avoids thread synchronization overhead, mutex contention, race conditions, and OS thread context switching. High throughput is achieved using non-blocking I/O multiplexing (`epoll` on Linux or `kqueue` on BSD/macOS), which allows a single thread to monitor tens of thousands of client socket connections concurrently and dispatch incoming byte buffers without blocking."

#### 2. How do you implement a robust distributed lock in Redis, and what are the failure pitfalls?
*Model Answer*:
"To implement a distributed lock, we use `SET lock_key unique_token NX EX <seconds>`. `NX` guarantees mutual exclusion, and `EX` prevents deadlocks if the holding node crashes. When unlocking, we must execute an atomic Lua script that verifies `GET(lock_key) == unique_token` before executing `DEL`, preventing a thread from deleting a lock that expired and was subsequently acquired by another process. The main pitfall is lock expiration during a long Stop-The-World JVM GC pause or network partition, which can be mitigated by lock renewal heartbeats (like Redisson's Watchdog) or fencing tokens."

#### 3. How does a Redis Sorted Set (`ZSET`) work internally, and why is it preferred for real-time gaming leaderboards?
*Model Answer*:
"A `ZSET` is implemented using a dual data structure: a Hash Table and a Skip List. The Hash Table maps members to scores with $O(1)$ lookup time, while the Skip List maintains the elements in sorted order by score with $O(\log N)$ insertion, deletion, and rank lookup. It is preferred for real-time leaderboards because inserting or updating a player's score (`ZADD` or `ZINCRBY`) and querying the top ranks (`ZREVRANGE 0 99`) executes in $O(\log N)$ time, avoiding expensive SQL table scans and sorting operations on high-frequency gaming events."

### Keywords you must mention in an interview
* **Single-Threaded Event Loop** & **I/O Multiplexing (`epoll` / `kqueue`)**
* **Data Structures**: Simple Dynamic String (SDS), Dict, Skip List (`ZSET`), Listpack
* **`SET NX EX` with Atomic Lua Script Deletion**
* **Token-Bucket & Sliding Window Rate Limiting**
* **Persistence Mechanics**: RDB (Snapshot) vs AOF (`appendfsync everysec`)
* **Redis Cluster (16,384 Hash Slots & Hash Tags `{...}`)**
* **Eviction Policies (`maxmemory-policy`, LRU vs LFU)**
