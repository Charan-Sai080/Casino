# Cryptographic Provably Fair Algorithms & Randomness Architecture

## 1. Introduction
### What is this tool/concept?
**Provably Fair** is a cryptographic protocol and algorithmic verification system used in modern iGaming that allows players to mathematically prove that the casino did not rig, manipulate, or know the outcome of a game round prior to the player placing their bet, and that the outcome was not altered after the bet was placed.

Rather than relying on blind trust or opaque third-party auditing certifications, Provably Fair uses **cryptographic commitments**, **keyed hashes (HMAC-SHA256)**, and **client-contributed entropy** so that anyone with a browser console or Python script can independently verify game results.

### A simple, intuitive analogy for how it works
Imagine playing a coin-flip or dice game with a stranger over the telephone:
* **Unprovable / Blind Trust**: The stranger says, *"Tell me your guess: heads or tails?"* You say *"Heads"*. The stranger pauses and says, *"Sorry, I flipped tails, you lose."* You have no way of knowing whether the stranger actually flipped tails or simply lied because you guessed heads.
* **Provably Fair (The Locked Envelope & Die Roll)**:
  1. Before you place any bet, the stranger rolls a die inside a locked titanium box. They take a photograph of the die, stamp it with a cryptographic wax seal (the `SHA-256(Server Seed)`), and mail you the wax seal hash.
  2. You inspect the hash: the stranger has committed to their secret outcome, but you cannot see what is inside the box yet.
  3. You now contribute your own secret die roll: you roll a 6-sided die on your table and shout into the phone: *"My seed is 4 (Client Seed)!"*
  4. The final outcome is computed by combining both values together: `Result = (Box Value + Your Value) mod Outcomes`.
  5. The stranger reveals the key to the box. You verify that the key matches the original wax seal hash and that your choice directly determined the outcome. Neither party could cheat!

### Where does it fit in the modern tech stack?
Provably Fair sits at the mathematical core of CasinoCore's game outcome generation engine:
* **Security / Cryptographic Layer (Spring Boot)**: Generates Cryptographically Secure Pseudo-Random Numbers (CSPRNG) for server seeds, manages HMAC-SHA256 state machines, and tracks incremental nonces.
* **Persistence Layer (PostgreSQL)**: Stores hashed server seed commitments in active game sessions, locking them prior to bet placement.
* **Verification API & Client UI**: Exposes public endpoints and browser verification widgets where players can input past seeds and re-run the mathematical formula.

```
                  BEFORE BET PLACED:
      [ Server generates CSPRNG Server Seed ]
                         │
                         ▼
             SHA-256(Server Seed) ──► Published to Player (Commitment)
                         │
                   BET PLACED:
                         │
     Player provides Client Seed + System increments Nonce
                         │
                         ▼
        HMAC-SHA256(Server Seed, Client Seed:Nonce)
                         │
                         ▼
             Deterministic Game Outcome
                 (e.g., Crash 2.45x)
                         │
                 AFTER ROUND / ROTATION:
                         │
             Server reveals unhashed Server Seed
                         │
                         ▼
        Player verifies hash and outcome locally!
```

---

## 2. Why We Use It
### What problem does this solve?
1. **The Trust Deficit in Virtual Gaming**: In traditional physical casinos, players watch a physical dealer shuffle cards or inspect the roulette wheel. In online games, outcomes are generated in closed-source server code. Without cryptographic proof, players suspect the algorithm reduces win rates when bets are large.
2. **Insider Cheating & Malicious Operators**: Even if an operator's server is hacked or an engineer has database access, they cannot manipulate outcomes mid-flight without breaking cryptographic hash verification.
3. **Decentralized Auditability**: Eliminates the need for expensive, opaque quarterly auditor stamps. Every player acts as an independent auditor on every single round.

### What did engineers do before this existed?
* **Standard `java.util.Random` or `Math.random()`**: Primitive Pseudo-Random Number Generators (PRNGs) like Linear Congruential Generators (LCG). These algorithms have tiny internal state spaces and are completely predictable: observing a few sequential numbers allows an attacker to reverse-engineer the internal seed and predict all future game cards or dice rolls!
* **Proprietary Certified RNG Black Boxes**: Casinos purchased certified hardware RNG appliances and published paper certificates on their websites. Players still had zero mathematical proof that their specific bet wasn't cheated.

### What are the primary benefits for a business or engineering team?
* **Unshakeable Player Trust & Marketing Advantage**: Modern players (especially in crypto and Web3 gaming) demand cryptographic proof before placing bets.
* **Dispute Elimination**: Customer support tickets claiming *"Your game cheated me on round #5012"* can be answered with automated verification links showing the exact mathematical derivation.
* **Tamper-Evident Operations**: Database administrators cannot silently alter game records without invalidating the cryptographic hash chains.

---

## 3. How It Works Internally
### High-level architecture (core engine, protocols, data structures)
The Provably Fair protocol operates as an immutable state machine using three inputs:
1. **Server Seed ($S$)**: A 256-bit high-entropy secret string generated by the casino server using a Cryptographically Secure Pseudo-Random Number Generator (CSPRNG).
2. **Client Seed ($C$)**: An arbitrary string chosen by the player (or their browser), representing the player's entropy.
3. **Nonce ($N$)**: An integer starting at 0 that increments by 1 for every bet placed with the current seed pair ($0, 1, 2, ...$).

#### The Three Cryptographic Steps
1. **Commitment Phase (Pre-Bet)**:
   The server generates $S$ and publishes the SHA-256 hash commitment to the client:
   $$H = \text{SHA-256}(S)$$
   Because SHA-256 is a one-way collision-resistant hash function, the player knows the server has locked in $S$, but cannot deduce what $S$ is.
2. **Outcome Generation Phase (During Bet)**:
   When the player bets, the engine computes an HMAC (Hash-based Message Authentication Code) using SHA-256:
   $$\text{HMAC} = \text{HMAC-SHA256}(\text{Key} = S, \text{Message} = C \parallel \text{":"} \parallel N)$$
   The resulting 256-bit hexadecimal hash is converted into the game outcome.
3. **Verification Phase (Post-Session)**:
   When the player rotates their server seed, the server reveals the plain-text $S$. The player confirms:
   * $\text{SHA-256}(S) == H$ (The server never changed the seed).
   * Re-running the HMAC formula with $S, C, N$ yields the exact game result.

### Outcome Derivation Example (Casino Crash Multiplier)
To calculate a Crash game crash point from the HMAC string:
```java
// Convert the first 52 bits (13 hex characters) of HMAC into an integer
String hex = hmac.substring(0, 13);
long value = Long.parseLong(hex, 16);

// Normalize to a float in range [0, 1)
double r = value / Math.pow(2, 52);

// Apply 1% House Edge and Inverse Distribution
double multiplier;
if (r < 0.01) { // 1% instant house bust
    multiplier = 1.00;
} else {
    multiplier = Math.floor((0.99 / (1.0 - r)) * 100) / 100.0;
}
```

### Key concepts and vocabulary
* **PRNG vs CSPRNG**:
  * **PRNG (`java.util.Random`)**: Fast, but mathematically insecure. Given 2 consecutive 48-bit outputs, an observer can reconstruct the internal state in milliseconds.
  * **CSPRNG (`java.security.SecureRandom`)**: Reads entropy from the underlying OS kernel (`/dev/urandom`), cryptographically immune to state reconstruction.
* **Nonce**: Prevents players from having to request and verify a new Server Seed on every single spin. One Server Seed can be used for thousands of bets by incrementing the nonce.
* **HMAC (Hash-based Message Authentication Code)**: Combines a secret key and message using a cryptographic hash function, guaranteeing that any change to either the key or message produces an entirely uncorrelated, unpredictable output (the **Avalanche Effect**).

### Underlying OS, network, or engine mechanics it relies on
* **Kernel Entropy Sources (`/dev/urandom` / `getrandom`)**:
  `SecureRandom` relies on the OS kernel's entropy pool, fed by physical hardware noise (CPU jitter, keyboard timings, interrupt timings). The kernel uses ChaCha20 or AES to expand pool entropy into cryptographically secure pseudo-random bytes.
* **One-Way Pre-Image Resistance**:
  SHA-256 guarantees that finding an $S$ such that $\text{SHA-256}(S) = H$ requires $2^{256}$ brute-force computational operations—physically impossible even with all supercomputers on Earth operating for billions of years.

---

## 4. Real-Life Scenarios & Behaviors
### Scenario A: Local Development
* **Spring Boot Provably Fair Engine Implementation**:
```java
@Service
public class ProvablyFairService {

    private final SecureRandom secureRandom = new SecureRandom();

    public String generateServerSeed() {
        byte[] bytes = new byte[32]; // 256 bits of entropy
        secureRandom.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public String hashSeed(String seed) {
        return DigestUtils.sha256Hex(seed);
    }

    public double calculateCrashMultiplier(String serverSeed, String clientSeed, long nonce) {
        String message = clientSeed + ":" + nonce;
        String hmac = new HmacUtils(HmacAlgorithms.HMAC_SHA_256, serverSeed).hmacHex(message);

        // Take first 13 hex characters (52 bits)
        long h = Long.parseLong(hmac.substring(0, 13), 16);
        double e = Math.pow(2, 52);
        double r = h / e;

        // 1% House Edge rule
        if (r < 0.01) {
            return 1.00;
        }
        return Math.floor((0.99 / (1.0 - r)) * 100.0) / 100.0;
    }
}
```
* **Local Verification via Python**:
  Developers and QA test fairness using standalone terminal scripts:
```python
import hmac, hashlib

server_seed = "d3b07384d113edec49eaa6238ad5ff00"
client_seed = "player_favorite_number_777"
nonce = 1

msg = f"{client_seed}:{nonce}".encode()
sig = hmac.new(server_seed.encode(), msg, hashlib.sha256).hexdigest()
h = int(sig[:13], 16)
r = h / (2**52)
mult = 1.0 if r < 0.01 else (0.99 / (1.0 - r))
print(f"Verified Multiplier: {mult:.2f}x")
```

### Scenario B: CI/CD & Testing
* **Statistical Distribution & Kolmogorov-Smirnov Tests**:
  Automated CI pipeline tests generate 100,000 game outcomes and run Chi-Squared ($\chi^2$) and distribution variance tests to confirm:
  * Theoretical Return To Player (RTP) equals programmed RTP (e.g., 99.00% $\pm 0.1\%$).
  * Zero correlation between client seed choices and server seed generation.
* **Deterministic Replay Unit Tests**:
  Testing known vectors to guarantee byte-for-byte reproducibility across architecture platforms (ARM64 vs x86_64).

### Scenario C: Production Scale
* **Active vs Rotated Seed State Management**:
  * An active session maintains a single unrevealed `server_seed` in PostgreSQL and Redis.
  * Every bet atomically increments `nonce` in Redis (`INCR nonce:user_101`).
  * When a player presses "Rotate Seed":
    1. The active `server_seed` is retired and marked `REVEALED` in PostgreSQL.
    2. A new `server_seed` is generated, and its `SHA-256` hash is returned in the API response.
    3. The revealed plain-text seed is sent to the client, allowing full historical round verification.
* **Performance Considerations**:
  HMAC-SHA256 calculations take less than 2 microseconds of CPU time. Generating seeds in memory incurs near-zero overhead compared to database persistence.

### Scenario D: Failure & Recovery
* **Premature Seed Leakage**:
  If an API bug exposes the unhashed `server_seed` before the player finishes their rounds, the player can predict all future outcomes with subsequent nonces.
  * *Mitigation*: The database schema stores active seeds in an isolated table accessible only by internal microservice credentials, strictly returning `hashed_server_seed` over public REST/WebSocket DTOs until rotation.
* **Nonce Drift & Desynchronization**:
  If a bet fails in the database, but the nonce was incremented, the verification sequence could drift.
  * *Mitigation*: The nonce is tracked directly inside the PostgreSQL `journal_transactions` table row alongside the bet record, ensuring nonce increments are transactionally bound to financial ledger commits.

---

## 5. Interview Cheat Sheet
### Top 3 questions recruiters/senior engineers ask about this topic

#### 1. What is the fundamental difference between `java.util.Random` and `java.security.SecureRandom`, and why does it matter in gaming?
*Model Answer*:
"`java.util.Random` is a standard Pseudo-Random Number Generator (PRNG) using a 48-bit Linear Congruential Formula (LCG). It is designed for computational speed, not security. Because its internal state is small, an attacker who observes just two consecutive numbers can predict all past and future outputs. In contrast, `SecureRandom` is a Cryptographically Secure PRNG (CSPRNG) that gathers non-deterministic entropy from the host OS kernel (`/dev/urandom`). It has high entropy (typically 256 bits) and is mathematically immune to state reconstruction, making it mandatory for generating secret cryptographic seeds and keys in financial and gaming platforms."

#### 2. Explain how the Provably Fair commitment scheme prevents both the player and the casino from cheating.
*Model Answer*:
"The system uses a commitment scheme with client-contributed entropy. Before the bet, the casino commits to a secret `Server Seed` by publishing its SHA-256 hash. The casino cannot change the seed mid-game because doing so would break the pre-image hash verification. Meanwhile, the outcome is determined by combining the Server Seed with a player-selected `Client Seed` and an incremental `Nonce` via `HMAC-SHA256`. The player cannot predict the outcome because the Server Seed remains secret. When the round completes and seeds rotate, the plaintext seed is revealed. The player verifies both that the seed matches the pre-committed hash and that the mathematical formula yields the exact outcome."

#### 3. Why is an incremental Nonce used instead of generating a new Server Seed for every single bet?
*Model Answer*:
"Generating and rotating a Server Seed on every single bet would be computationally noisy and introduce poor user experience, as the server would have to reveal and renegotiate seed commitments on every spin. By introducing an incremental Nonce ($N = 0, 1, 2, ...$), the casino can commit to a single high-entropy Server Seed for an entire player session (e.g. hundreds of bets). Every bet produces an entirely unique, unpredictable HMAC output due to SHA-256's avalanche effect, while keeping the verification workflow clean and performant."

### Keywords you must mention in an interview
* **Cryptographic Commitment Scheme (SHA-256 Pre-Image)**
* **CSPRNG (`SecureRandom` / `/dev/urandom`) vs PRNG (`Math.random`)**
* **HMAC-SHA256 (Keyed-Hash Message Authentication)**
* **Server Seed, Client Seed, and Incremental Nonce**
* **Avalanche Effect & Collision Resistance**
* **Deterministic Outcome Derivation**
* **Mathematical Reproducibility / Independent Verification**
* **Return To Player (RTP) & House Edge Invariants**
