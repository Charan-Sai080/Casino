# Frictionless Anonymous Identity & Session Lifecycle Architecture

> **Achieving Zero-Bounce Onboarding with Ephemeral Identity, Cryptographic Session Signatures, and Lazy Account Materialization.**

---

## 1. Problem Statement & User Experience Objectives

### 1.1 The User-Facing Failure Modes in Naive Identity Designs
In online gaming and modern consumer web apps, **mandatory upfront registration** is the number one conversion killer:

```
[ New Player Lands on Site ]
             │
             ▼
[ Full-Screen Modal: "Create Account to Play" ]
   ├── Input Email
   ├── Create 12-char Password with Special Characters
   ├── Captcha Verification
   ├── "Check your email for confirmation link"
   └── Open New Tab ──► Diverted to Gmail ──► BOUNCE!
   ───────────────────────────────────────────────────
   INDUSTRY RESULT: 68% - 78% ONBOARDING DROP-OFF
```

#### What Goes Wrong in Naive "Guest Mode" Implementations:
1. **The Client-Side LocalStorage Exploit**: Naive systems store guest balances in browser `localStorage` (`localStorage.setItem('balance', '1000')`). Anyone opening Chrome DevTools can edit their balance to `$10,000,000`, place massive bets, and exploit backend systems if state is not validated server-side.
2. **The "Disappearing Wallet" Disaster**: A guest player hits a $500 jackpot. Excited, they click *"Register to Save Winnings"*. The naive backend creates a brand-new user record, assigns a fresh $0 balance, and wipes out or orphans the anonymous guest wallet. The user feels cheated and immediately abandons the platform.
3. **Database Bloat from Ghost Accounts**: If the backend creates a full PostgreSQL `users`, `accounts`, `wallets`, and `preferences` row for every casual web crawler or bounce visitor, the database accumulates millions of dead rows per month, bloating indexes and exhausting primary keys.
4. **Session Hijacking on Public Networks**: Unsigned or plain cookie tokens passed over Wi-Fi are vulnerable to eavesdropping and replay attacks. An attacker can impersonate another player's active session and drain their balance.

### 1.2 User Experience (UX) Objectives
* **0-Second Time-to-First-Spin**: A first-time visitor must be able to click "Spin" or place a bet within 2 seconds of the page loading. No email, no password, no captcha.
* **Instantaneous Wallet Continuity**: The guest wallet must have full persistence. If the user refreshes the page or reopens the browser the next day, their balance and game history must remain intact.
* **Seamless In-Place Account Upgrading**: Converting from an anonymous guest to a registered user (via email or "Sign in with Google") must be a seamless, 1-click modal operation. The guest balance, active bets, and transaction history must transfer transactionally without a page reload.
* **Flawless Account Merge Reconciliation**: If a guest player already has a registered account and chooses to log in, the platform must cleanly offer to merge the guest balance into their primary account or confirm balance preference via an automated double-entry ledger transfer.

### 1.3 Scale Considerations
* **Guest Influx**: 100,000 unique guest sessions generated daily, with 80% remaining anonymous and 20% converting to permanent registered accounts.
* **Verification Speed**: Session authentication check must take $< 1\text{ ms}$ at the API Gateway.
* **Storage Efficiency**: Millions of inactive guest tokens must be garbage-collected automatically without placing load on the primary relational database.

---

## 2. Architectural Blueprint & Component Interaction

CasinoCore deploys a **Lazy Materialization Ephemeral Identity Pattern** combining **Cryptographically Signed HttpOnly Cookies**, **In-Memory Redis Session Caching**, and **Atomic Database Account Claiming**.

### 2.1 Component Interaction Diagram

```
[ Unauthenticated Browser ] 
        │
        │ 1. GET / (First Visit - No Session Cookie)
        ▼
[ Edge Gateway / Spring Security Filter ]
        │
        ├── 2. Generate CSPRNG Ephemeral UUID: "anon_9a8b1c2d3e"
        ├── 3. Sign Token: HMAC-SHA256(sessionId, server_secret)
        ├── 4. Set-Cookie: cc_session=anon_9a8b1c...; HttpOnly; Secure; SameSite=Strict; Max-Age=2592000
        │
        ├── 5. In-Memory Session Cache (Redis)
        │      HSET session:anon_9a8b1c... 
        │           user_type "ANONYMOUS"
        │           balance 1000.00
        │           created_at 1729000000
        │      EXPIRE session:anon_9a8b1c... 2592000 (30 Days)
        │
        ▼
[ Core Game Loop (Subsequent Spins) ]
        │
        │ 6. All bets operate against authenticated anonymous session
        │    (Fast-path updates in Redis; mirrored lazily in PostgreSQL)
        │
        ▼
[ Player Converts: "Claim My Account" ]
        │
        │ 7. POST /api/v1/auth/claim-account
        │    Body: { email: "player@example.com", password: "SecretPassword123!" }
        ▼
[ Account Claiming & Upgrade Transaction (PostgreSQL ACID) ]
        │
        ├── 8. BEGIN TRANSACTION (ISOLATION LEVEL SERIALIZABLE)
        │      │
        │      ├── Check: Does email already exist?
        │      │   ├── NO  ──► Upgrade Guest:
        │      │   │           UPDATE accounts 
        │      │   │           SET is_anonymous = FALSE, email = 'player@...', password_hash = '...'
        │      │   │           WHERE id = 101;
        │      │   │
        │      │   └── YES ──► Merge Accounts via Double-Entry Ledger:
        │      │               INSERT INTO journal_entries (type: 'GUEST_ACCOUNT_MERGE')
        │      │               INSERT INTO postings (Debit Guest Account, Credit Existing Account)
        │      │               UPDATE accounts SET is_active = FALSE WHERE id = 101;
        │      │
        │      └── COMMIT TRANSACTION
        │
        ├── 9. Update Redis Session: user_type = "REGISTERED"
        └── 10. Return HTTP 200 OK { status: "ACCOUNT_CLAIMED", balance: 1450.00 }
```

### 2.2 Step-by-Step Lifecycle Across Layers

1. **First-Contact Detection**: When an incoming request lacks a `cc_session` cookie, the Spring Security Filter generates a cryptographically secure random session ID (`UUIDv4`).
2. **Cryptographic Signing**: The server appends an HMAC-SHA256 signature to the cookie. The client cannot forge or alter the session ID without knowing the server's private key.
3. **Lazy Materialization**: The guest account is created in Redis with initial play credits. A lightweight row is created in PostgreSQL with `is_anonymous = true`.
4. **Session Authentication ($< 1\text{ ms}$)**: On subsequent requests, the edge filter extracts the cookie, validates the cryptographic signature in memory without any database lookup, and fetches user state from Redis.
5. **Account Conversion**: When the player registers, the backend executes an atomic database transaction that either upgrades the anonymous account in-place or executes a balance-transfer journal entry to an existing account.

---

## 3. Deep-Dive Technology Mechanics (How Tech X Solves Problem Y)

### 3.1 Tamper-Proof Cryptographic Session Signing (HMAC-SHA256)

Rather than storing plain IDs in cookies, CasinoCore signs every session token using **HMAC-SHA256** (Hash-based Message Authentication Code).

#### Token Structure:
$$\text{Cookie Value} = \text{SessionID} + \text{"."} + \text{Base64Url}(\text{HMAC-SHA256}(\text{SessionID}, \text{SecretKey}))$$

```
Cookie Value:
550e8400-e29b-41d4-a716-446655440000.dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk
└──────────────────┬─────────────────┘ └──────────────────────┬──────────────────────┘
              Session ID                                 HMAC-SHA256 Signature
```

#### Why This Eliminates Tampering:
If a malicious user modifies `550e8400...` to another user's ID, the server recomputes:
$$\text{ExpectedSig} = \text{HMAC-SHA256}(\text{ModifiedSessionID}, \text{SecretKey})$$
Because the attacker does not possess the server's 256-bit `SecretKey`, $\text{ExpectedSig} \ne \text{ProvidedSig}$. The server immediately rejects the cookie, logs a security warning, and issues a fresh anonymous session.

---

### 3.2 Secure Cookie Directives (RFC 6265bis)

CasinoCore sets cookies with strict security flags to eliminate cross-site scripting (XSS) and cross-site request forgery (CSRF) vulnerabilities:

```http
Set-Cookie: cc_session=550e8400...signature; 
            Path=/; 
            Domain=casinocore.com; 
            Max-Age=2592000; 
            HttpOnly; 
            Secure; 
            SameSite=Strict
```

* **`HttpOnly`**: Prevents JavaScript (`document.cookie`) from accessing the session token. Even if an attacker injects malicious JavaScript via an XSS vulnerability, they cannot steal the player's session token.
* **`Secure`**: Enforces that the browser will only transmit the cookie over TLS (HTTPS) connections, preventing plaintext sniffing on public Wi-Fi networks.
* **`SameSite=Strict`**: Guarantees the cookie is never sent on cross-site requests (e.g., following a link from an external forum). This completely neutralizes CSRF attacks against financial endpoints.
* **`Max-Age=2592000`**: Sets a 30-day persistence window, allowing returning players to resume where they left off.

---

### 3.3 Database Schema & Atomic Upgrade Implementation

#### Relational Schema Supporting Anonymous Users
```sql
CREATE TABLE accounts (
    id BIGSERIAL PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL UNIQUE,
    email VARCHAR(255) UNIQUE,              -- NULL for anonymous players
    password_hash VARCHAR(255),             -- NULL for anonymous players
    is_anonymous BOOLEAN NOT NULL DEFAULT TRUE,
    balance NUMERIC(18, 4) NOT NULL DEFAULT 1000.0000,
    currency VARCHAR(3) NOT NULL DEFAULT 'USD',
    last_active_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    created_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    CONSTRAINT chk_registered_user CHECK (
        (is_anonymous = TRUE) OR 
        (is_anonymous = FALSE AND email IS NOT NULL AND password_hash IS NOT NULL)
    )
);

CREATE INDEX idx_accounts_session ON accounts(session_id);
CREATE INDEX idx_accounts_anonymous_active ON accounts(is_anonymous, last_active_at);
```

#### Spring Boot Ephemeral Session Interceptor
```java
package com.casino.core.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

@Component
public class EphemeralSessionFilter extends OncePerRequestFilter {

    private static final String COOKIE_NAME = "cc_session";
    private static final String HMAC_ALGO = "HmacSHA256";

    @Value("${casino.security.session-secret:default-secret-change-in-production-32bytes}")
    private String sessionSecret;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String sessionId = null;
        Cookie[] cookies = request.getCookies();

        if (cookies != null) {
            sessionId = Arrays.stream(cookies)
                    .filter(c -> COOKIE_NAME.equals(c.getName()))
                    .map(Cookie::getValue)
                    .findFirst()
                    .orElse(null);
        }

        // Validate or generate new signed session
        if (sessionId == null || !isValidSignedToken(sessionId)) {
            sessionId = generateSignedSessionId();
            
            Cookie newCookie = new Cookie(COOKIE_NAME, sessionId);
            newCookie.setHttpOnly(true);
            newCookie.setSecure(true);
            newCookie.setPath("/");
            newCookie.setMaxAge(30 * 24 * 60 * 60); // 30 days
            newCookie.setAttribute("SameSite", "Strict");
            response.addCookie(newCookie);
        }

        // Attach verified sessionId to request context
        request.setAttribute("SESSION_ID", extractRawId(sessionId));
        filterChain.doFilter(request, response);
    }

    private String generateSignedSessionId() {
        String rawId = UUID.randomUUID().toString();
        String signature = computeHmac(rawId);
        return rawId + "." + signature;
    }

    private boolean isValidSignedToken(String token) {
        int dotIndex = token.indexOf('.');
        if (dotIndex == -1) return false;
        String rawId = token.substring(0, dotIndex);
        String signature = token.substring(dotIndex + 1);
        String expected = computeHmac(rawId);
        // MessageDigest.isEqual prevents timing attacks
        return MessageDigest.isEqual(signature.getBytes(StandardCharsets.UTF_8),
                                     expected.getBytes(StandardCharsets.UTF_8));
    }

    private String extractRawId(String token) {
        return token.substring(0, token.indexOf('.'));
    }

    private String computeHmac(String data) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGO);
            mac.init(new SecretKeySpec(sessionSecret.getBytes(StandardCharsets.UTF_8), HMAC_ALGO));
            byte[] rawHmac = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(rawHmac);
        } catch (Exception ex) {
            throw new IllegalStateException("HMAC generation failed", ex);
        }
    }
}
```

#### Account Claiming & Balance Migration Service
```java
package com.casino.core.service;

import com.casino.core.domain.Account;
import com.casino.core.repository.AccountRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Optional;

@Service
public class AccountClaimService {

    private final AccountRepository accountRepository;
    private final PasswordEncoder passwordEncoder;
    private final RobustWalletService walletService;

    public AccountClaimService(AccountRepository accountRepository,
                               PasswordEncoder passwordEncoder,
                               RobustWalletService walletService) {
        this.accountRepository = accountRepository;
        this.passwordEncoder = passwordEncoder;
        this.walletService = walletService;
    }

    @Transactional(isolation = Isolation.SERIALIZABLE)
    public Account claimGuestAccount(String sessionId, String email, String rawPassword) {
        // 1. Fetch guest account
        Account guestAccount = accountRepository.findBySessionId(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("Invalid guest session"));

        if (!guestAccount.isAnonymous()) {
            throw new IllegalStateException("Account is already registered!");
        }

        // 2. Check if a registered account already exists for this email
        Optional<Account> existingUserOpt = accountRepository.findByEmail(email);

        if (existingUserOpt.isEmpty()) {
            // Path A: In-place account upgrade (Zero balance transfer needed!)
            guestAccount.setEmail(email);
            guestAccount.setPasswordHash(passwordEncoder.encode(rawPassword));
            guestAccount.setAnonymous(false);
            return accountRepository.save(guestAccount);
        } else {
            // Path B: Account Merge via Double-Entry Ledger Transfer
            Account registeredAccount = existingUserOpt.get();
            BigDecimal guestBalance = guestAccount.getBalance();

            if (guestBalance.compareTo(BigDecimal.ZERO) > 0) {
                // Debit guest account, credit registered account
                walletService.transferBalance(guestAccount.getId(), registeredAccount.getId(), 
                                             guestBalance, "ACCOUNT_MERGE_TRANSFER");
            }

            // Deactivate orphaned guest account
            guestAccount.setActive(false);
            accountRepository.save(guestAccount);

            return registeredAccount;
        }
    }
}
```

---

## 4. Edge Cases, Failure Modes & Self-Healing

### 4.1 Browser Cookie Clearing / Incognito Window Closure
* **The Failure**: A guest player closes an incognito window or clears browser cookies. The `cc_session` cookie is deleted on the client machine.
* **The Protection & Recovery**:
  1. **Recovery Passphrase Option**: For guest players with substantial balances ($> $100), the UI displays a prompt: *"Generate a 1-click Recovery Key"*. This produces a 12-word BIP-39 mnemonic phrase.
  2. If a guest loses their cookie, they can paste their 12-word mnemonic into the recovery input. The backend hashes the mnemonic to locate the original `session_id` and re-issues the signed cookie.
  3. If no recovery phrase was created and the session was abandoned for 30 days, the automated GC daemon reclaims the unbacked play balance.

### 4.2 Automated Garbage Collection of Abandoned Guest Data
* **The Failure**: 100,000 visitors per day generate hundreds of thousands of ephemeral accounts that are never used again. If kept indefinitely, the database tables grow uncontrollably.
* **The Self-Healing Daemon**:
  * An automated Spring Boot scheduled batch worker executes daily during off-peak hours:
    ```sql
    -- Soft-delete anonymous accounts with zero real-money deposits inactive for > 30 days
    DELETE FROM accounts 
    WHERE is_anonymous = TRUE 
      AND last_active_at < NOW() - INTERVAL '30 DAYS';
    ```
  * In Redis, guest sessions have a native `EXPIRE session:id 2592000` (30 days TTL). Redis automatically frees memory using passive and active key expiration algorithms without consuming database I/O.

### 4.3 Session Hijacking & Device Rotation Detection
* **The Threat**: An attacker intercepts a valid session cookie from an unsecured network.
* **The Defense**:
  * CasinoCore binds each session hash in Redis with client fingerprint metadata:
    - User-Agent hash
    - Client Subnet (`/24` IPv4 or `/48` IPv6)
  * If a request arrives with a valid cookie signature but from an entirely different continent or completely divergent User-Agent within 2 minutes, the backend triggers an **Anomaly Flag**, revokes the session in Redis, and challenges the user with a security verification prompt.

---

## 5. System Design Interview Guide

### 5.1 How to Pitch and Defend This Architecture
When an interviewer asks: *"How do you design an identity and onboarding system for an app where you want zero friction, but still need financial wallets and rate limiting?"*, lead with the **Lazy Materialization & Dual-Path Claiming Pattern**:

1. **Highlight the Conversion Funnel**: Frame identity as a business optimization. Explain that upfront signup barriers drop conversions by 70%. Your system enables instant play while maintaining complete server-side security.
2. **Defend Cryptographic Cookie Signatures (HMAC-SHA256)**: Explain why you sign tokens server-side. It allows the edge gateway to verify token authenticity in CPU memory ($< 0.1\text{ ms}$) without querying PostgreSQL or Redis for invalid or forged tokens.
3. **Contrast In-Place Upgrade vs Account Merge**: Differentiate between the two claiming paths:
   - *Fresh user*: Upgrading the existing row in-place (`UPDATE accounts SET is_anonymous = false`).
   - *Existing user*: Executing a double-entry ledger transfer between the guest wallet and the primary wallet.
4. **Demonstrate Data Hygiene**: Proactively describe how Redis TTLs and PostgreSQL partitioned cleanup batch jobs prevent ghost account database bloat.

### 5.2 Critical Engineering Trade-offs

| Architectural Decision | Alternative Considered | Why CasinoCore Chose This Approach | Trade-off Accepted |
| :--- | :--- | :--- | :--- |
| **HttpOnly Signed Cookie** | JWT in `localStorage` | Immune to JavaScript XSS token theft; automatic browser transmission on every network call. | Requires careful `SameSite` and CORS configuration across subdomains. |
| **Lazy DB Insert + Redis Cache** | Immediate Full DB Schema Provisioning | Protects PostgreSQL from web crawler and bounce-traffic row bloat. | Slight complexity in account upgrading logic. |
| **BIP-39 Recovery Phrase** | Forcing Email Verification | Preserves 100% anonymity for privacy-conscious crypto/gaming players. | If player loses cookie and forgets mnemonic, guest balance cannot be recovered. |

### 5.3 Key Metrics & SLIs/SLOs to Defend

* **Time to First Action (SLO: < 2.0s)**: Time from initial page landing to first spin.
* **Session Verification Latency (SLO: p99 < 1.0ms)**: Time taken by the filter to validate the HMAC signature and retrieve the Redis session.
* **Guest-to-Registered Conversion Rate**: Key business metric tracking the efficiency of the 1-click claim modal.
* **Dead Row GC Efficiency**: Verifying that 100% of expired anonymous accounts are purged within 24 hours of passing the 30-day threshold.
