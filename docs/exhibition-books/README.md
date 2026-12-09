# CasinoCore Complete Engineering Curriculum (7-Book Series)

**Audience:** Written for **zero-knowledge teammates** who need to understand and explain what we built, **solo learners** who want to rebuild this entire production system from scratch without an AI assistant, and **presenters preparing for hard-mode engineering Q&A** at tomorrow's exhibition.

---

## Master Syllabus

| Book | Title | What You Will Master |
|---|---|---|
| **Book 1** | [01-book-web-java-and-spring-boot.md](file:///Users/charancherry/dev/ccWorkSpace/Casino/docs/exhibition-books/01-book-web-java-and-spring-boot.md) | Web fundamentals (HTTP, JSON, Cookies), Java 17 $\rightarrow$ Spring Boot 3.3.4 (`IoC/DI`, `@RestController`, `@Service`, Filters, `GlobalExceptionHandler`), and building the API layer from scratch. |
| **Book 2** | [02-book-postgresql-flyway-and-financial-ledger.md](file:///Users/charancherry/dev/ccWorkSpace/Casino/docs/exhibition-books/02-book-postgresql-flyway-and-financial-ledger.md) | PostgreSQL 16, Flyway (`V1__init.sql`, `V2`), Hibernate `ddl-auto=validate`, `BigDecimal` money math, Append-Only Ledger, Race Conditions, `PESSIMISTIC_WRITE`, Lock Ordering, and `Idempotency-Key`. |
| **Book 3** | [03-book-cryptography-and-game-algorithms.md](file:///Users/charancherry/dev/ccWorkSpace/Casino/docs/exhibition-books/03-book-cryptography-and-game-algorithms.md) | Provably Fair Cryptography (`SHA-256` commitment, `HMAC-SHA256`), uniform byte scaling, Fisher-Yates 52-card shuffle, `GameEngine` vs `GameSettlementService`, Dice math, and Blackjack state machine (`SPLIT`, `SURRENDER`, `DOUBLE_DOWN`, Push=Loss). |
| **Book 4** | [04-book-websockets-redis-and-rabbitmq.md](file:///Users/charancherry/dev/ccWorkSpace/Casino/docs/exhibition-books/04-book-websockets-redis-and-rabbitmq.md) | Real-time STOMP WebSockets (`/ws/casino`, `/user/queue/blackjack`, hole-card `"??"` security), Redis (Sessions, Rate Limiting, ZSET Leaderboards), Dual-Write problem $\rightarrow$ Transactional Outbox, RabbitMQ topic exchange, Idempotent Consumers, and DLQ. |
| **Book 5** | [05-book-react-tailwind-and-frontend-engineering.md](file:///Users/charancherry/dev/ccWorkSpace/Casino/docs/exhibition-books/05-book-react-tailwind-and-frontend-engineering.md) | HTML/CSS $\rightarrow$ React 19, Vite 6 proxy, Tailwind CSS v4 `@theme`, `shadcn/ui`, Axios + `401 -> POST /api/sessions` bootstrap, Zustand, React Hook Form + Zod, Framer Motion (`Dice3D`), Web Audio API + ducking, and real React bugs we solved. |
| **Book 6** | [06-book-devops-linux-oracle-vps-and-cicd.md](file:///Users/charancherry/dev/ccWorkSpace/Casino/docs/exhibition-books/06-book-devops-linux-oracle-vps-and-cicd.md) | Docker & Docker Compose, Oracle Cloud 1 GB `E2.1.Micro` tuning (4 GB swap, `-Xmx300m -XX:+UseSerialGC`), `systemd`, Nginx reverse proxy + WebSockets + `try_files` `/dice` `403` fix, Ubuntu `iptables` rule-order debugging, Let's Encrypt Certbot HTTPS, and GitHub Actions CI/CD. |
| **Book 7** | [07-book-exhibition-qa-hard-mode-and-newbie-briefing.md](file:///Users/charancherry/dev/ccWorkSpace/Casino/docs/exhibition-books/07-book-exhibition-qa-hard-mode-and-newbie-briefing.md) | **Exhibition Survival Kit:** 3-minute newbie briefing, complete Technology & Algorithm Index, 20+ Hard-Mode Q&A questions & exact answers, and "What I Learned & Challenges Faced" story. |

---

## How to Use This Series Before Tomorrow's Exhibition
1. **If you are a complete newbie on the team (30 mins):** Read **Book 7** first (the 3-minute briefing + Q&A), then skim the "Mental Model" section at the top of Books 1–6.
2. **If you are defending technical questions on stage (1–2 hours):** Read **Book 7** (Hard-Mode Q&A) + **Books 2, 3, 4, and 6** (where the toughest concurrency, cryptography, distributed systems, and Linux/DevOps questions come from).
3. **If you want to rebuild CasinoCore alone from zero without AI:** Follow **Books 1 $\rightarrow$ 6** in order—every technology, algorithm, architecture pattern, and real-world pitfall is documented step by step.
