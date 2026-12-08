# Milestone 6: Manual Oracle Cloud VPS Deployment & HTTPS (`cherrys-casino.work.gd`)

**Mode:** Manual execution by user via SSH (step-by-step, one sub-milestone at a time).  
**Target Domain:** `https://cherrys-casino.work.gd` (DNS managed via DNSEXIT)  
**Target Host:** Oracle Cloud Free Tier Compute VPS (Ubuntu 22.04 / 24.04 LTS)

---

## Architecture & Plan Improvements

```
Browser (HTTPS :443)
   │
   ▼
cherrys-casino.work.gd (DNSEXIT A Record -> OCI Public IP)
   │
   ▼
Oracle Cloud VCN Security List (80, 443, 22) + OS Firewall (iptables/ufw)
   │
   ▼
Nginx on VPS Host (:80 -> redirect, :443 TLS via Let's Encrypt Certbot)
   ├── /          -> /var/www/casinocore (Vite production dist/)
   ├── /api/*     -> proxy_pass http://127.0.0.1:8080
   └── /ws/*      -> proxy_pass http://127.0.0.1:8080 (WebSocket Upgrade headers)
                        │
                        ▼
               Docker Compose Stack (bound to 127.0.0.1)
                 ├── casinocore-backend (Spring Boot, SPRING_PROFILES_ACTIVE=prod)
                 ├── casino_postgres (Postgres 16 + Flyway V1/V2)
                 ├── casino_redis (Redis 7)
                 └── casino_rabbitmq (RabbitMQ 3)
```

### Critical Oracle Cloud Gotchas (Fixed in This Plan)
1. **Dual Firewall:** Oracle Cloud blocks ports `80` and `443` in **two** places: the OCI VCN Security List *and* the VM's OS `iptables`/`ufw`. Both must be opened.
2. **1 GB RAM Limitation (`VM.Standard.E2.1.Micro`) & 4-Part Solution:**
   - **Why it happens:** In single-AD Free Tier regions like `ap-hyderabad-1`, Ampere `A1.Flex` is often out of capacity, leaving `VM.Standard.E2.1.Micro` (1 OCPU, 1 GB RAM, 46.6 GB SSD). Default Spring Boot + Postgres + Redis + RabbitMQ + compiling (`mvn` / `vite`) would exceed 1 GB and trigger the Linux **OOM Killer**.
   - **Solution 1 — 4 GB Swapfile:** Create a 4 GB `/swapfile` (`vm.swappiness=10`) on the 46.6 GB SSD so memory spikes never crash processes.
   - **Solution 2 — Offload Builds:** Build `target/*.jar` and `casino-frontend/dist/` on your Mac (or GitHub Actions) and `scp` them to the VPS instead of compiling on the 1 GB VM.
   - **Solution 3 — Memory Caps:** Run Spring Boot with `-Xms128m -Xmx300m -XX:+UseSerialGC` (low-overhead GC for 1 vCPU), cap Redis (`--maxmemory 64mb`), and keep RabbitMQ/Postgres lean (~650–750 MB total steady-state).
   - **Solution 4 — Host Nginx:** Nginx serves static files in ~10 MB RAM and proxies `/api/` + `/ws/` to `127.0.0.1:8080`.
3. **DNS Before Certbot:** Verify `dig +short cherrys-casino.work.gd` returns your VPS public IP *before* running `certbot --nginx`, otherwise Let's Encrypt HTTP-01 validation fails.
4. **Never Expose `:8080` / `:5432` / `:6379` / `:5672` Publicly:** Bind backend and databases to `127.0.0.1` so only Nginx on port `443` is public.

---

## Divided Sub-Milestones

- **M6.1 — OCI Firewall, SSH & Server Prep:** SSH in, check RAM/arch, add swap if <= 2 GB RAM, open OCI VCN ports (`80`, `443`) + OS firewall, install Docker, Nginx, Certbot, Node, and Java/Git.
- **M6.2 — DNS Record (`cherrys-casino.work.gd`):** Update DNSEXIT `A` record to VPS public IP and verify DNS propagation.
- **M6.3 — Clone Repo, Start Infra & Backend (`prod` profile):** Clone repo, create `.env.prod` with strong DB/RabbitMQ passwords, build & run Spring Boot + Postgres (Flyway `V1` + `V2`) + Redis + RabbitMQ bound to `127.0.0.1:8080`.
- **M6.4 — Build Frontend & Configure Nginx Reverse Proxy:** Run `npm ci && npm run build` in `casino-frontend/`, copy `dist/` to `/var/www/casinocore`, configure Nginx for `/`, `/api/`, and `/ws/` (WebSocket headers).
- **M6.5 — Let's Encrypt HTTPS via Certbot:** Run `sudo certbot --nginx -d cherrys-casino.work.gd`, verify auto-renewal (`certbot renew --dry-run`), and confirm `SESSION_COOKIE_SECURE=true` works over HTTPS.
- **M6.6 — Live Production Smoke Test:** Test `https://cherrys-casino.work.gd` in browser (Dice, Blackjack STOMP WebSockets, Fairness, Stats) and check logs.
