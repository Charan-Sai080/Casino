# CasinoCore Production Deployment Walkthrough (Oracle Cloud VPS + Nginx + Certbot)

This lesson documents every command and architectural decision used to deploy **CasinoCore** to **`https://cherrys-casino.work.gd`** on an Oracle Cloud Free Tier Ubuntu 24.04 VPS (`129.225.127.28`).

---

## Architecture Overview

```
Browser (HTTPS :443)
   │
   ▼
cherrys-casino.work.gd (DNSEXIT A Record -> 129.225.127.28)
   │
   ▼
OCI VCN Security List (22, 80, 443) + Ubuntu iptables (443, 80 above REJECT)
   │
   ▼
Nginx on Host (:80 -> 301 redirect, :443 Let's Encrypt TLS)
   ├── /api/admin/ -> 403 Forbidden (blocked from public internet)
   ├── /api/       -> http://127.0.0.1:8080 (REST + X-Forwarded-Proto)
   ├── /ws/        -> http://127.0.0.1:8080 (WebSocket Upgrade + 86400s timeout)
   └── /           -> /var/www/casinocore (Vite static dist/ + SPA fallback)
```

---

## Step-by-Step What We Did & Why

### 1. Uploading Prebuilt Artifacts (`scp` vs Building on VPS)
- **What we did:** Built `target/core-0.0.1-SNAPSHOT.jar` (`./mvnw -DskipTests package`) and `casino-frontend/dist/` (`npm run build`) on macOS, then uploaded them via `scp`:
  ```bash
  scp -i /Users/charancherry/dev/ssh-key-2026-12-08.key target/core-0.0.1-SNAPSHOT.jar ubuntu@129.225.127.28:~/casino/app.jar
  scp -i /Users/charancherry/dev/ssh-key-2026-12-08.key -r casino-frontend/dist ubuntu@129.225.127.28:~/casino/frontend-dist
  ```
- **Why:** Compiling Java and bundling 2,200+ JS modules spikes to 1.5–2 GB RAM, which would stall or OOM a 1 GB `VM.Standard.E2.1.Micro` VPS. Treating the VPS strictly as a runtime host keeps deployments fast and reliable.
- **Real-World `scp -r` Gotcha:** If `~/casino/frontend-dist` *already* exists on the VPS, `scp -r casino-frontend/dist ...:~/casino/frontend-dist` places the files inside `~/casino/frontend-dist/dist/` instead of overwriting `frontend-dist/`. Remove the old folder first (`rm -rf ~/casino/frontend-dist`) or copy from `frontend-dist/dist/*` so Nginx serves the latest `index.html` and `favicon.svg`.

### 2. Starting Backing Services & `systemd` Backend Service
- **What we did:** Started Postgres 16, Redis 7, and RabbitMQ 3 via `docker compose up -d`, copied `frontend-dist/*` to `/var/www/casinocore/`, and created `/etc/systemd/system/casinocore.service`:
  - Activated `SPRING_PROFILES_ACTIVE=prod` (using `application-prod.properties`, strict Flyway `V1` + `V2`, `ddl-auto=validate`, `SESSION_COOKIE_SECURE=true`).
  - Capped JVM memory with `-Xms128m -Xmx300m -XX:+UseSerialGC`.
- **Why `systemd`?** Unlike running `java -jar` in an SSH terminal (which dies as soon as you close your laptop), `systemd` runs the backend 24/7 in the background, starts it automatically on reboot, and restarts it after 10 seconds if it ever crashes.

### 3. Configuring Nginx Reverse Proxy (`/etc/nginx/sites-available/casinocore`)
- **What we did:**
  - Served `/var/www/casinocore` with `try_files $uri /index.html;` (note: **without `$uri/`**!) so React Router URLs (`/dice`, `/blackjack`, `/fairness`, `/stats`) work on direct page refresh.
  - **Real-World Gotcha (`403 Forbidden` on `/dice` reload):** We initially had `try_files $uri $uri/ /index.html;`, which caused Nginx to see the `/var/www/casinocore/dice/` asset folder (where `dice-1.png`..`dice-6.png` live), redirect `/dice` $\rightarrow$ `/dice/`, and return `403 Forbidden` because `/dice/` has no `index.html`. Removing `$uri/` fixes it immediately.
  - Proxied `/api/` to `http://127.0.0.1:8080` with `X-Forwarded-Proto $scheme` (so Spring Boot knows requests arrived over HTTPS and sets `Secure` cookies properly).
  - Proxied `/ws/` with `Upgrade` and `Connection "upgrade"` headers and `proxy_read_timeout 86400s` (so STOMP/SockJS WebSockets stay open without dropping every 60 seconds).
  - Blocked `/api/admin/` (`return 403;`) from the public internet.
- **Why same-origin Nginx?** Putting both the React UI and Spring Boot API under `https://cherrys-casino.work.gd` eliminates CORS errors and third-party cookie blocking.

### 4. Real-World Debugging: Ubuntu `iptables` Rule Order
- **What happened:** Even after opening ports `80` and `443` in Oracle Cloud's VCN Security List, `curl http://cherrys-casino.work.gd/` failed with `Connection refused` in `15ms`.
- **Root cause:** `sudo iptables -L INPUT --line-numbers -n` showed:
  ```
  4    ACCEPT     tcp dpt:22
  5    REJECT     all -- reject-with icmp-host-prohibited
  6    ACCEPT     tcp dpt:443
  7    ACCEPT     tcp dpt:80
  ```
  `iptables` evaluates rules **top-to-bottom** and stops at the first match—so line 5 (`REJECT`) blocked traffic before lines 6–7 (`443`/`80`) were ever reached!
- **Fix:** Deleted rules 7 and 6, inserted `80` and `443` at line 5 (**above** `REJECT`), and persisted with `sudo netfilter-persistent save`.

### 5. Let's Encrypt HTTPS with Certbot
- **What we did:**
  ```bash
  sudo certbot --nginx -d cherrys-casino.work.gd --non-interactive --agree-tos --register-unsafely-without-email --redirect
  sudo certbot renew --dry-run
  ```
- **Why:** Certbot verified domain ownership over port `80` (HTTP-01 challenge), obtained a free TLS certificate (`/etc/letsencrypt/live/cherrys-casino.work.gd/fullchain.pem`), updated Nginx to serve HTTPS on `:443` and redirect `:80 -> :443`, and scheduled automatic background renewal (`renew --dry-run` passed).
