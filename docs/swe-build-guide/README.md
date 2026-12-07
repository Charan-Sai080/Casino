# CasinoCore SWE Build Guide: From HTML, CSS & Intermediate Java to Full-Stack Distributed Systems

Welcome. This guide is written for a developer who currently knows **HTML, CSS, and intermediate Java** (OOP, interfaces, collections, exceptions, basic JDBC/SQL) and wants to build **CasinoCore** completely alone—without an LLM or coding agent—while leveling up to **Software Engineer (SWE)** readiness.

> **Why this project matters for an SWE role:**
> Most portfolio projects are basic CRUD apps. CasinoCore solves real engineering problems that companies test in SWE interviews: **financial ACID invariants**, **race-condition prevention**, **cryptographic fairness**, **real-time WebSockets**, **Transactional Outbox + RabbitMQ event-driven workers**, **Redis rate limiting & leaderboards**, and **contract-strict React integration**.

---

## 1. How an SWE Thinks Before Writing Code

When you build alone without an AI assistant, your biggest enemy is **building everything at once and getting lost in bugs**. Follow these four SWE habits:

1. **Invariants First, Features Second**
   Before writing a controller, define what must *never* break:
   - Money is never created or destroyed (`Account.balance` only changes through an append-only `WalletTransaction` ledger).
   - A retried request (`Idempotency-Key`) never charges the player twice.
   - A player never sees the server's secret seed before rotating it, nor the dealer's hidden hole card before standing.
2. **Vertical Slices, Not Horizontal Layers**
   Don't write all 20 entities, then all 20 repositories, then all 15 controllers. Build one complete vertical slice at a time (e.g., *Session + Wallet* -> test it -> *Dice* -> test it -> *Blackjack* -> test it).
3. **Contract Before UI**
   Lock down exact HTTP paths, JSON field names, and error formats (`docs/api-contract.generated.json`) before writing a single line of React.
4. **Automate Verification Early**
   Write JUnit tests for invariants and `curl` / shell smoke tests against Docker so you always know *what* broke the moment you change something.

---

## 2. Bridging Your Current Skills to This Stack

| What You Already Know | What You Will Learn in CasinoCore | Where It Lives in the Repo |
|---|---|---|
| Java classes, interfaces, `BigDecimal`, exceptions | Spring Boot 3.3.4 DI (`@Service`, `@Repository`, `@RestController`), JPA, `@Transactional` | `src/main/java/com/casino/core/` |
| Basic SQL (`SELECT`, `INSERT`, `UPDATE`) | PostgreSQL ACID transactions, `PESSIMISTIC_WRITE` row locks, append-only ledgers | `domain/`, `repository/`, `service/WalletService.java` |
| Standard library (`java.security`) | SHA-256 commitments, `HMAC-SHA256`, deterministic Fisher-Yates shuffle | `fairness/`, `game/card/ProvablyFairDeckService.java` |
| HTTP request/response | WebSockets + STOMP (`/ws/casino`, `/user/queue/blackjack`), session principals | `ws/`, `game/blackjack/BlackjackController.java` |
| Single-app execution | Docker Compose, Transactional Outbox, RabbitMQ topic exchange, DLQ, Redis ZSETs | `docker-compose.yml`, `event/`, `event/worker/` |
| HTML + CSS | Vite, React 19, JSX, Tailwind CSS v4 `@theme`, Zustand, React Hook Form + Zod | `casino-frontend/` |

---

## 3. Chapter Index (Suggested Solo Build Order)

Build the system in this exact order—do not skip ahead until the current chapter's verification checks pass:

1. **[Chapter 1: From Intermediate Java to Spring Boot, Docker & ACID Ledger](file:///Users/charancherry/dev/ccWorkSpace/Casino/docs/swe-build-guide/01-java-to-spring-and-docker.md)**
   *Week 1–2* — Infrastructure (`docker-compose.yml`), Spring Boot mental model, Session auth, `Account` + `WalletTransaction` ledger, pessimistic locking, and idempotency.
2. **[Chapter 2: Provably Fair Cryptography, Reusable Game Engine, Dice & STOMP Blackjack](file:///Users/charancherry/dev/ccWorkSpace/Casino/docs/swe-build-guide/02-provably-fair-and-game-engines.md)**
   *Week 3–4* — `ProvablyFairService`, `GameEngine` abstraction, Dice math, and real-time Blackjack state machine over WebSockets/STOMP.
3. **[Chapter 3: Transactional Outbox, RabbitMQ Workers, Redis & Observability](file:///Users/charancherry/dev/ccWorkSpace/Casino/docs/swe-build-guide/03-distributed-events-and-observability.md)**
   *Week 5* — Solving dual-write bugs with `OutboxEvent`, async Stats/Leaderboard/Audit workers, Dead-Letter Queues, Redis rate limiting, and Prometheus metrics.
4. **[Chapter 4: From HTML & CSS to React 19, Tailwind v4 & STOMP Frontend](file:///Users/charancherry/dev/ccWorkSpace/Casino/docs/swe-build-guide/04-html-css-to-react-frontend.md)**
   *Week 6–7* — Modern JS for Java devs, Vite proxy, Tailwind v4 `@theme`, Axios + Zustand, Dice 3D UI, live STOMP Blackjack table, Fairness verifier, and Stats dashboard.
5. **[Chapter 5: Solo Build Checklist, Debugging Playbook & SWE Interview Prep](file:///Users/charancherry/dev/ccWorkSpace/Casino/docs/swe-build-guide/05-swe-interview-and-solo-checklist.md)**
   *Week 8* — End-to-end verification checklist, common pitfalls, and how to explain this architecture in SWE interviews.

---

## 4. Existing Reference Files in This Repo

Keep these open as reference material while studying each chapter:
- **System Requirements:** [`requirements.md`](file:///Users/charancherry/dev/ccWorkSpace/Casino/requirements.md)
- **Topic Deep-Dives:** [`lessons/`](file:///Users/charancherry/dev/ccWorkSpace/Casino/lessons) (`postgresql-ledger.md`, `idempotency.md`, `redis.md`, `websockets.md`, `message-brokers-eda.md`, `provably-fair.md`, `observability.md`)
- **API Contract (Generated):** [`docs/api-contract.generated.md`](file:///Users/charancherry/dev/ccWorkSpace/Casino/docs/api-contract.generated.md)
- **Frontend Asset & Design Spec:** [`milestones/frontend-assets.md`](file:///Users/charancherry/dev/ccWorkSpace/Casino/milestones/frontend-assets.md)
