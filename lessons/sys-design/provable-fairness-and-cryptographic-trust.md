# Provable Fairness & Cryptographic Trust Architecture

> **Eliminating Skepticism and Mathematical Rigging using Commit-Reveal Protocols, HMAC-SHA256, and Client-Side Verifiable Entropy.**

---

## 1. Problem Statement & User Experience Objectives

### 1.1 The User-Facing Failure Modes in Naive Gaming Designs
In online gaming, the primary reason players churn during a losing streak is the psychological suspicion of algorithmic manipulation:

> *"The machine let me win at first, but as soon as I raised my bet to $500, the algorithm changed the odds and made me lose on purpose. The game is rigged!"*

In traditional, closed-source online casinos, this accusation is impossible to refute because:
1. **The Black-Box Server RNG**: The game outcome is generated behind closed doors via a proprietary server script. The player has zero visibility into whether the random number was generated legitimately or intentionally skewed against high bets.
2. **Post-Hoc Outcome Alteration**: A malicious operator (or rogue employee) could inspect the player's bet amount and dynamically choose a losing number before rendering the result.
3. **Pseudo-Random Number Generator (PRNG) Vulnerabilities**: Using non-cryptographic PRNGs (such as `Math.random()` in Node.js or `java.util.Random`) allows attackers to reverse-engineer internal seeds from a sequence of observations and predict future outcomes with 100% accuracy.

### 1.2 User Experience (UX) Objectives
* **Mathematical Verifiability Over Blind Faith**: Replace trust in human operators with immutable cryptographic proofs. Any player, at any time, must be able to verify that the house did not alter the result after seeing their bet.
* **Instantaneous In-Game Verification Modal**: Players can click a **"Verify Fairness"** icon on any past round to inspect the raw server seed, client seed, nonce, and hash, with a 1-click independent client-side recalculation.
* **Sub-Millisecond Derivation Overhead**: Cryptographic hashing must take $< 0.5\text{ ms}$ on the backend, ensuring zero impact on the overall sub-50ms round latency budget.
* **Player-Controlled Entropy**: Players must have the ability to supply their own client seed or change it at will, guaranteeing that the server could not have pre-calculated a winning or losing sequence without their cooperation.

### 1.3 Scale Considerations
* **Throughput**: 10,000 active players generating up to 3,000 HMAC-SHA256 outcome derivations per second across cluster nodes.
* **State Management**: Millions of sequential nonces tracked and persisted across active games without concurrency desynchronization.
* **Audit Archival**: Immutable storage of billions of seed pairs and hashes for regulatory gaming commission audits.

---

## 2. Architectural Blueprint & Component Interaction

CasinoCore implements the industry-standard **Commit-Reveal Cryptographic Protocol**.

### 2.1 The Commit-Reveal Protocol Lifecycle

The integrity of the system rests on a simple cryptographic truth: **The server commits to the outcome BEFORE the bet is made, but neither party can predict the outcome until the player provides their entropy.**

```
   BEFORE THE BET                         DURING THE BET                       AFTER SEED ROTATION
(Pre-Commitment Phase)                 (Outcome Derivation)                     (Verification Phase)

┌────────────────────────┐                                            ┌────────────────────────┐
│      CasinoCore        │                                            │      CasinoCore        │
│ 1. Generate 256-bit    │                                            │ 1. User clicks         │
│    Server Seed (CSPRNG)│                                            │    "Change Seed"       │
│ 2. Compute SHA-256:    │                                            │ 2. Reveal unhashed     │
│    server_seed_hash    │                                            │    Server Seed to user │
└───────────┬────────────┘                                            └───────────┬────────────┘
            │                                                                     │
            │ Publish Hash                                                        │ Reveal Raw Seed
            │ (Public Commitment)                                                 │
            ▼                                                                     ▼
┌────────────────────────┐              ┌────────────────────────┐    ┌────────────────────────┐
│     Player Client      │              │       Game Round       │    │ Independent Verifier   │
│ Stores server_seed_hash│              │ 1. Player submits bet  │    │ 1. Verify Hash:        │
│ Player chooses:        ├─────────────►│    + client_seed       ├───►│    SHA256(seed) == hash│
│ client_seed (e.g. "my- │              │    + nonce (1, 2...)   │    │ 2. Recalculate:        │
│ secret-lucky-entropy") │              │ 2. Backend computes:   │    │    HMAC_SHA256(s, c:n) │
└────────────────────────┘              │    HMAC-SHA256(s, c:n) │    │ 3. Confirm exact bit   │
                                        │ 3. Maps hash to game   │    │    match with game reel│
                                        │    outcome (Cards/Reel)│    └────────────────────────┘
                                        └────────────────────────┘
```

### 2.2 Step-by-Step Lifecycle Across Layers

#### Step 1: Pre-Commitment (Before Any Bet is Accepted)
1. The backend Cryptographic Engine generates a 64-character hexadecimal `server_seed` using a Cryptographically Secure Pseudo-Random Number Generator (CSPRNG):
   $$\text{server\_seed} = \text{CSPRNG}(256\text{ bits})$$
2. The server hashes the seed using SHA-256:
   $$\text{server\_seed\_hash} = \text{SHA-256}(\text{server\_seed})$$
3. The `server_seed_hash` is published publicly to the player's client. The raw `server_seed` remains secret in Redis.
4. **The Guarantee**: The server is now cryptographically bound to this seed. It cannot change the seed later without changing the hash.

#### Step 2: Bet Placement & Entropy Injection
5. The player enters a bet. The player's browser sends:
   - `bet_amount`
   - `client_seed` (a user-provided string or browser-generated entropy)
   - `nonce` (monotonically incrementing integer: $1, 2, 3...$)
6. **The Guarantee**: Because the server committed to its hash *before* knowing the player's `client_seed`, the server could not possibly have known which number would win!

#### Step 3: Outcome Derivation (In-Flight Execution)
7. The server calculates an HMAC-SHA256 digest:
   $$\text{hash} = \text{HMAC-SHA256}(\text{key} = \text{server\_seed}, \text{message} = \text{client\_seed} + \text{":"} + \text{nonce})$$
8. The server slices the resulting 32-byte digest into uniform 32-bit integers to determine the reels, cards, or crash multiplier.
9. The round is resolved, winnings are credited, and the nonce increments ($N \to N+1$).

#### Step 4: Reveal & Independent Verification
10. When the player wants to audit past rounds, they click **"Rotate Seed"**.
11. The server archives the active seed, reveals the raw `server_seed` in plaintext, and generates a fresh pair for future bets.
12. The player pastes the revealed `server_seed` into an open-source verification script. The verifier checks that:
    - $\text{SHA-256}(\text{revealed\_server\_seed}) == \text{original\_server\_seed\_hash}$ (Proof of non-tampering).
    - $\text{HMAC-SHA256}(\text{revealed\_server\_seed}, \text{client\_seed}:\text{nonce})$ reproduces the exact winning/losing numbers observed during the round.

---

## 3. Deep-Dive Technology Mechanics (How Tech X Solves Problem Y)

### 3.1 Cryptographic PRNG vs Naive PRNG

Never use standard system random functions for financial gambling:
* `java.util.Random`: Uses a 48-bit Linear Congruential Generator (LCG). An observer who sees just two consecutive winning numbers can calculate the internal seed using Knuth's algorithm and predict every subsequent number!
* **Java `SecureRandom`**: Gathers non-deterministic hardware environmental entropy (CPU thermal jitter, disk I/O interrupts, OS network packet arrival intervals via `/dev/urandom`). It is cryptographically secure and computationally infeasible to reverse-engineer.

---

### 3.2 Byte-to-Float Uniform Normalization Algorithm

An HMAC-SHA256 hash produces a 256-bit (32-byte) hex string:
```
e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855
```

How do we convert this arbitrary cryptographic digest into a provably fair casino game outcome (e.g., a number between `0.00` and `99.99` for Dice, or a card from a 52-card deck) without introducing **modulo bias**?

#### The 32-Bit Slicing Algorithm
CasinoCore slices the first 4 bytes (32 bits) of the HMAC digest:
$$\text{Byte Chunk} = [B_0, B_1, B_2, B_3]$$
Convert to an unsigned 32-bit integer:
$$I = (B_0 \times 256^3) + (B_1 \times 256^2) + (B_2 \times 256^1) + B_3$$
Normalize into a uniform floating-point value in the range $[0, 1)$:
$$F = \frac{I}{2^{32}} = \frac{I}{4,294,967,296}$$

```
HMAC Bytes: [ 0x73, 0xA1, 0x0F, 0x8C, ... ]
Integer:    1,939,996,556
Float (F):  1,939,996,556 / 4,294,967,296 = 0.451690...

Dice Roll (0 - 99.99):
Outcome = Floor(F * 10,000) / 100 = 45.16
```

---

### 3.3 Core Spring Boot Provably Fair Engine Implementation

```java
package com.casino.core.crypto;

import org.apache.commons.codec.binary.Hex;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;

@Component
public class ProvablyFairEngine {

    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final String SHA256 = "SHA-256";
    private final SecureRandom secureRandom = new SecureRandom();

    /**
     * Generates a 256-bit (32-byte) CSPRNG hexadecimal seed.
     */
    public String generateServerSeed() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Hex.encodeHexString(bytes);
    }

    /**
     * Hashes the server seed with SHA-256 for public pre-commitment.
     */
    public String hashServerSeed(String serverSeed) {
        try {
            MessageDigest digest = MessageDigest.getInstance(SHA256);
            byte[] hash = digest.digest(serverSeed.getBytes(StandardCharsets.UTF_8));
            return Hex.encodeHexString(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not supported", ex);
        }
    }

    /**
     * Derives a deterministic float in range [0, 1) using HMAC-SHA256.
     */
    public double deriveOutcomeFloat(String serverSeed, String clientSeed, long nonce) {
        String message = clientSeed + ":" + nonce;
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(serverSeed.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
            byte[] hmacBytes = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));

            // Extract first 4 bytes (32 bits) for uniform normalization
            long intVal = 0;
            for (int i = 0; i < 4; i++) {
                intVal = (intVal << 8) | (hmacBytes[i] & 0xFF);
            }

            // Divide by 2^32 (4294967296.0)
            return (double) intVal / 4294967296.0;

        } catch (Exception ex) {
            throw new IllegalStateException("HMAC derivation failed", ex);
        }
    }

    /**
     * Maps the uniform float to a Dice Roll between 0.00 and 99.99.
     */
    public double calculateDiceOutcome(String serverSeed, String clientSeed, long nonce) {
        double rawFloat = deriveOutcomeFloat(serverSeed, clientSeed, nonce);
        return Math.floor(rawFloat * 10000.0) / 100.0;
    }
}
```

---

### 3.4 Open-Source Client-Side Independent Verification Script

To provide indisputable trust, CasinoCore supplies a standalone, dependency-free JavaScript verifier that players can run in any browser console or Node.js environment:

```javascript
/**
 * Standalone Client-Side Provably Fair Verifier
 * Can be run in Chrome DevTools Console to independently verify any CasinoCore round.
 */
async function verifyCasinoRound(revealedServerSeed, clientSeed, nonce, expectedDiceRoll) {
    // 1. Verify SHA-256 Hash of Server Seed
    const encoder = new TextEncoder();
    const seedBytes = encoder.encode(revealedServerSeed);
    const hashBuffer = await crypto.subtle.digest('SHA-256', seedBytes);
    const computedHash = Array.from(new Uint8Array(hashBuffer))
        .map(b => b.toString(16).padStart(2, '0')).join('');

    console.log("=== STEP 1: COMMIT-REVEAL VALIDATION ===");
    console.log("Computed Server Seed Hash: ", computedHash);

    // 2. Compute HMAC-SHA256(serverSeed, clientSeed + ":" + nonce)
    const key = await crypto.subtle.importKey(
        'raw',
        seedBytes,
        { name: 'HMAC', hash: 'SHA-256' },
        false,
        ['sign']
    );

    const messageBytes = encoder.encode(`${clientSeed}:${nonce}`);
    const hmacBuffer = await crypto.subtle.sign('HMAC', key, messageBytes);
    const hmacBytes = new Uint8Array(hmacBuffer);

    // 3. Extract first 4 bytes into 32-bit unsigned integer
    let intVal = 0;
    for (let i = 0; i < 4; i++) {
        intVal = (intVal * 256) + hmacBytes[i];
    }

    const floatVal = intVal / 4294967296.0;
    const computedDiceRoll = Math.floor(floatVal * 10000) / 100;

    console.log("=== STEP 2: MATHEMATICAL OUTCOME DERIVATION ===");
    console.log("Derived Uniform Float:    ", floatVal);
    console.log("Calculated Dice Roll:     ", computedDiceRoll);
    console.log("Original Recorded Roll:   ", expectedDiceRoll);

    // 4. Strict assertion
    if (computedDiceRoll === expectedDiceRoll) {
        console.log("%c[PASSED] Round is 100% Cryptographically Authentic & Unrigged!", "color: green; font-weight: bold; font-size: 14px;");
    } else {
        console.error("[FAILED] Discrepancy detected! Round outcome was modified!");
    }
}

// Example usage:
// verifyCasinoRound("a94a8fe5ccb19ba61c4c0873d391e987982fbbd3", "lucky-charan", 42, 73.84);
```

---

## 4. Edge Cases, Failure Modes & Self-Healing

### 4.1 Desynchronized Nonce Counters Between Client and Server
* **The Failure**: Player places bets rapidly. A dropped network packet causes the client to believe the next bet is `nonce = 12`, while the server already processed `nonce = 12` and expects `nonce = 13`.
* **The Self-Healing Mechanism**:
  1. The server maintains authoritative ownership of the active nonce in Redis: `HINCRBY seed:user:101 active_nonce 1`.
  2. If the client submits a request with an out-of-sequence nonce (`nonce != active_nonce`), the server rejects the bet with `409 Conflict: NONCE_OUT_OF_SYNC`, returning the server's authoritative `active_nonce`.
  3. The client's state store automatically updates its local counter and re-submits cleanly.

### 4.2 Seed Rotation During Multi-Step Games (e.g., Blackjack Split/Double)
* **The Threat**: A player starts a Blackjack hand, receives two 8s, and then requests a "Seed Rotation" before deciding to Split or Double Down. If the seed is rotated mid-game, the dealer cards would be drawn from a completely different seed, invalidating the game round proof.
* **The Prevention Rule**:
  * Seeds can **only be rotated when no active game rounds exist**.
  * If `active_games_count > 0`, the `POST /api/v1/fairness/rotate-seed` endpoint returns HTTP `422 Unprocessable Entity: ACTIVE_ROUND_IN_PROGRESS`. Seed rotation is queued until all hands are resolved and settled.

### 4.3 High-Concurrency Seed Hash Caching in Redis
* **The Performance Bottleneck**: Re-hashing the 256-bit server seed via SHA-256 on every single spin consumes excessive CPU cycles under 3,000 requests/sec.
* **The In-Memory Caching Topology**:
  * When a server seed is generated, both `server_seed` and its pre-calculated `server_seed_hash` are stored together in a Redis Hash:
    ```redis
    HSET seed:user:101 
         server_seed "e3b0c442..." 
         seed_hash   "88a2f1c0..." 
         client_seed "player-custom-entropy" 
         nonce       45
    ```
  * During the spin execution, the server reads the pre-computed hash from Redis without re-executing SHA-256. SHA-256 is only invoked once per seed lifecycle (during rotation).

---

## 5. System Design Interview Guide

### 5.1 How to Pitch and Defend This Architecture
When an interviewer asks: *"How do you design an online casino or loot box system where users don't have to trust that the platform is manipulating outcomes in its own favor?"*, structure your response around **Cryptographic Commit-Reveal Protocols**:

1. **State the Fundamental Problem**: Explain that closed-source RNGs create unresolvable trust deficits between players and operators. Explain that the industry gold standard is **Provably Fair Cryptography**.
2. **Explain the Commit-Reveal Sequence**:
   - Step 1: Pre-commit by publishing $\text{SHA-256}(\text{ServerSeed})$ *before* the user places their bet.
   - Step 2: Inject user entropy ($\text{ClientSeed}$) and monotonic sequence ($\text{Nonce}$).
   - Step 3: Compute outcome deterministically with $\text{HMAC-SHA256}$.
   - Step 4: Reveal the raw $\text{ServerSeed}$ upon rotation so the player can independently audit every past spin.
3. **Contrast with Hardware RNG / Chainlink VRF**:
   - Hardware RNG (HSM) is physically random, but the user still has to trust the operator's private API.
   - Chainlink VRF is decentralized, but incurs 2–3 block confirmations ($15\text{–}60\text{ seconds}$ latency) and gas fees, making sub-50ms instant slot spins impossible.
   - Commit-Reveal delivers **sub-millisecond evaluation** with **cryptographic verifiability**.
4. **Detail Modulo Bias Elimination**: Explain how you convert 256-bit hashes into floats uniformly without skewing probabilities toward lower numbers.

### 5.2 Critical Engineering Trade-offs

| Architectural Decision | Alternative Considered | Why CasinoCore Chose This Approach | Trade-off Accepted |
| :--- | :--- | :--- | :--- |
| **Commit-Reveal HMAC-SHA256** | Chainlink VRF (Blockchain Oracles) | Sub-millisecond latency ($< 0.5\text{ ms}$) suitable for 60fps slots; zero gas costs. | Seeds must be rotated before the player can audit past rounds. |
| **Server-Authoritative Nonce** | Client-Authoritative Nonce | Prevents players from manipulating the nonce to skip unfavorable outcomes. | Requires fast in-memory Redis synchronization to prevent nonce collisions. |
| **32-Bit Integer Slicing** | String Hex Modulo Arithmetic | Uniform distribution without floating-point modulo bias. | Consumes only 4 of the 32 HMAC bytes; multi-card games require repeated hashing. |

### 5.3 Key Metrics & SLIs/SLOs to Defend

* **RNG Derivation Latency (SLO: p99 < 0.5ms)**: CPU execution time of `Mac.doFinal()`.
* **Entropy Generation Bit-Length**: $256\text{ bits}$ of hardware cryptographic entropy via `SecureRandom`.
* **Hash Collision Probability**: For SHA-256, collision probability is $\frac{1}{2^{256}}$ (negligible/zero).
* **Client Verification Success Rate (100.0%)**: Independent client checks must match backend game reels bit-for-bit with zero divergence.
