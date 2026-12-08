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
2. **RAM Check (`1 GB` Micro vs `A1.Flex`):** If your VM is `VM.Standard.E2.1.Micro` (1 GB RAM), add a `2–4 GB` swapfile and avoid building Maven inside the VM (or use `VM.Standard.A1.Flex` ARM64 with 6–24 GB RAM).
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
