# Book 6: DevOps, Linux, Oracle Cloud VPS & CI/CD

> **Series:** CasinoCore Complete Engineering Curriculum (Book 6 of 7)  
> **Target Audience:** Teammates preparing to explain our production infrastructure (`https://cherrys-casino.work.gd`), and solo builders deploying a full-stack Spring Boot + React + Postgres + Redis + RabbitMQ app onto a 1 GB RAM Free Tier VPS.  
> **Core Files Covered:** `docker-compose.yml`, `.github/workflows/ci-cd.yml`, `pom.xml`, `lessons/oracle-free-tier-1gb-tuning.md`, `lessons/vps-deployment-walkthrough.md`, `lessons/ci-cd-github-actions.md`, `milestones/milestone-6-deployment.md`.

---

## 1. Mental Model: Local Dev vs. 1 GB Production Host

On your laptop (16+ GB RAM), you can run PostgreSQL, Redis, RabbitMQ, Maven builds, and Vite dev servers simultaneously without thinking about memory. On an **Oracle Cloud Free Tier `VM.Standard.E2.1.Micro`** (1 OCPU, **1 GB RAM**, 46.6 GB SSD), running everything naively crashes immediately.

Our production architecture follows one golden rule: **Separate the Build Machine from the Runtime Host.**
- **Build Machine (GitHub Actions / Mac):** Compiles Java (`./mvnw package`) and bundles React (`npm run build`), where 7–16 GB RAM is available.
- **Runtime Host (Oracle VPS):** Only runs the finished `app.jar`, static `dist/` files, Dockerized backing services, and Nginx—all tuned to fit comfortably inside ~650–750 MB RAM.

```text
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
   └── /           -> /var/www/casinocore (Vite static dist/ + try_files $uri /index.html)
```

---

## 2. Docker & Docker Compose ([docker-compose.yml](file:///Users/charancherry/dev/ccWorkSpace/Casino/docker-compose.yml))

Instead of installing PostgreSQL 16, Redis 7, and RabbitMQ 3 directly onto the host OS (and fighting version mismatches between macOS and Ubuntu), **Docker Compose** runs each dependency in an isolated container defined in [docker-compose.yml](file:///Users/charancherry/dev/ccWorkSpace/Casino/docker-compose.yml):

| Service | Image | Container Name | Ports | Persistent Volume |
|---|---|---|---|---|
| `postgres` | `postgres:16` | `casino_postgres` | `5432:5432` | `postgres_data:/var/lib/postgresql/data` |
| `redis` | `redis:7` | `casino_redis` | `6379:6379` | `redis_data:/data` |
| `rabbitmq` | `rabbitmq:3-management` | `casino_rabbitmq` | `5672:5672`, `15672:15672` | — |

### Production Security Rule: Never Expose Databases Publicly
In production ([milestone-6-deployment.md](file:///Users/charancherry/dev/ccWorkSpace/Casino/milestones/milestone-6-deployment.md)), backing services and Spring Boot (`:8080`) are bound to `127.0.0.1` (localhost) rather than `0.0.0.0`. Only Nginx on ports `80` and `443` is reachable from the public internet.

---

## 3. Oracle Cloud Free Tier & 1 GB RAM Tuning ([oracle-free-tier-1gb-tuning.md](file:///Users/charancherry/dev/ccWorkSpace/Casino/lessons/oracle-free-tier-1gb-tuning.md))

### Why `E2.1.Micro` Crashes by Default
In single-availability-domain Free Tier regions such as `ap-hyderabad-1`, Oracle Cloud's Ampere `VM.Standard.A1.Flex` is frequently out of capacity, leaving `VM.Standard.E2.1.Micro` (1 OCPU, 1 GB RAM, 46.6 GB SSD). Without tuning:
1. Compiling Maven or Vite spikes to **1.5–2 GB RAM**.
2. Default JVM G1GC + unbounded Redis/Postgres/RabbitMQ push memory past 1 GB, triggering the Linux **OOM Killer**, which abruptly kills `java` or `postgres`.

### The 4-Part Engineering Solution
1. **Add a 4 GB SSD Swapfile (`vm.swappiness=10`):**
   ```bash
   sudo fallocate -l 4G /swapfile
   sudo chmod 600 /swapfile
   sudo mkswap /swapfile
   sudo swapon /swapfile
   echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
   echo 'vm.swappiness=10' | sudo tee -a /etc/sysctl.conf
   sudo sysctl -p
   ```
   `vm.swappiness=10` tells the Linux kernel to keep hot application pages in RAM and only move cold pages to the 4 GB SSD swapfile.
2. **Offload Builds:** Never run `mvn` or `npm run build` on the VPS. Build on macOS or GitHub Actions and upload only `core-0.0.1-SNAPSHOT.jar` and `casino-frontend/dist/`.
3. **Cap Memory Across Every Process (~650–750 MB Steady State):**
   - **Spring Boot JVM:** `-Xms128m -Xmx300m -XX:+UseSerialGC` (`SerialGC` avoids multi-threaded GC metadata overhead on a 1 vCPU VM).
   - **Redis:** `--maxmemory 64mb --maxmemory-policy allkeys-lru`.
   - **PostgreSQL:** `shared_buffers=128MB`.
   - **RabbitMQ:** `vm_memory_high_watermark.absolute = 192MB`.
4. **Host Nginx:** Serves static frontend assets and terminates TLS in only ~10 MB RAM.

---

## 4. `systemd` Service Management (`casinocore.service`)

Running `java -jar app.jar` inside an SSH terminal dies the moment your SSH session closes. Instead, `/etc/systemd/system/casinocore.service` runs Spring Boot as a managed Linux daemon:
- Activates `SPRING_PROFILES_ACTIVE=prod` (enabling `application-prod.properties`, strict Flyway `V1` + `V2`, `ddl-auto=validate`, and `SESSION_COOKIE_SECURE=true`).
- Launches Java with `-Xms128m -Xmx300m -XX:+UseSerialGC`.
- Starts automatically on server reboot and restarts within 10 seconds if the process ever exits.
- Logs directly to `journalctl` (`sudo journalctl -u casinocore -n 40 --no-pager`).

---

## 5. Nginx Reverse Proxy, WebSockets & the `/dice/` `403` Fix

Nginx (`/etc/nginx/sites-available/casinocore`) serves four critical roles on `https://cherrys-casino.work.gd`:
1. **Same-Origin Static Serving (`/`):** Serves `/var/www/casinocore` (`casino-frontend/dist/`) with:
   ```nginx
   try_files $uri /index.html;
   ```
   **Why NO `$uri/`?** We originally wrote `try_files $uri $uri/ /index.html;`. Because `public/dice/` contains `dice-1.png`..`dice-6.png`, Nginx saw a real directory at `/var/www/casinocore/dice/`, redirected `/dice` $\rightarrow$ `/dice/`, and returned **`403 Forbidden`** (since `/dice/` has no `index.html`). Removing `$uri/` fixed React Router page reloads immediately!
2. **REST API Proxy (`/api/`):** Forwards to `http://127.0.0.1:8080` and passes `X-Forwarded-Proto $scheme` so Spring Boot knows the external request arrived over HTTPS and sets `Secure` session cookies.
3. **WebSocket Proxy (`/ws/`):** Forwards `/ws/` to `http://127.0.0.1:8080` with `Upgrade`, `Connection "upgrade"`, and `proxy_read_timeout 86400s` so STOMP WebSockets stay open without timing out after 60 seconds.
4. **Admin Endpoint Lock (`/api/admin/`):** Returns `403` directly at the edge so admin routes are never exposed to the public internet.

---

## 6. Dual Firewalls & Ubuntu `iptables` Rule-Order Debugging

Oracle Cloud blocks ports `80` and `443` in **two** places:
1. **OCI VCN Security List** (cloud network level: allow ingress TCP `22`, `80`, `443`).
2. **Ubuntu OS `iptables`** (VM level).

### The `Connection refused` in `15ms` Mystery
Even after opening `80` and `443` in OCI's VCN Security List, `curl http://cherrys-casino.work.gd/` failed with `Connection refused` in `15ms`. Running `sudo iptables -L INPUT --line-numbers -n` revealed why:
```text
4    ACCEPT     tcp dpt:22
5    REJECT     all -- reject-with icmp-host-prohibited
6    ACCEPT     tcp dpt:443
7    ACCEPT     tcp dpt:80
```
`iptables` evaluates rules **top-to-bottom** and stops at the first match. Line 5 (`REJECT`) rejected all non-SSH packets *before* lines 6 and 7 (`443` and `80`) were ever evaluated!

**Fix:** Delete rules 7 and 6, insert `ACCEPT` for `80` and `443` at line 5 (**above** `REJECT`), and persist across reboots with `sudo netfilter-persistent save`.

---

## 7. DNS & Let's Encrypt HTTPS with Certbot

1. **DNS First:** Point the DNSEXIT `A` record for `cherrys-casino.work.gd` to `129.225.127.28` and confirm propagation with `dig +short cherrys-casino.work.gd` *before* running Certbot (otherwise the HTTP-01 challenge fails).
2. **Certbot:**
   ```bash
   sudo certbot --nginx -d cherrys-casino.work.gd --non-interactive --agree-tos --register-unsafely-without-email --redirect
   sudo certbot renew --dry-run
   ```
   Certbot verifies domain ownership over port `80`, installs `/etc/letsencrypt/live/cherrys-casino.work.gd/fullchain.pem`, configures Nginx to redirect `:80` $\rightarrow$ `:443`, and sets up automatic background renewal.

---

## 8. GitHub Actions CI/CD Pipeline ([ci-cd.yml](file:///Users/charancherry/dev/ccWorkSpace/Casino/.github/workflows/ci-cd.yml))

Every push or pull request to `main` triggers `.github/workflows/ci-cd.yml` (with `concurrency` canceling superseded runs):

1. **`backend-ci` (Java 17 Temurin):**
   - Runs `./mvnw test` (all 202+ JUnit tests).
   - Runs `./mvnw -DskipTests package`.
   - On `push` to `main`, uploads `target/core-0.0.1-SNAPSHOT.jar` as `backend-jar`.
2. **`frontend-ci` (Node 20):**
   - Runs `npm ci && npm run build` inside `casino-frontend/`.
   - On `push` to `main`, uploads `casino-frontend/dist` as `frontend-dist`.
3. **`deploy` (`needs: [backend-ci, frontend-ci]`, `push` to `main` only):**
   - Uses 3 GitHub Secrets: `VPS_HOST` (`129.225.127.28`), `VPS_USER` (`ubuntu`), and `VPS_SSH_KEY`.
   - Uploads `app.jar.new` and `frontend-dist-new/` via `scp`.
   - On the VPS: runs `git pull --ff-only origin main`, swaps `app.jar`, copies `frontend-dist-new/*` to `/var/www/casinocore/`, preserves `~/casino/bg-music.mp3` into `/var/www/casinocore/sounds/bg-music.mp3`, and runs `sudo systemctl restart casinocore`.
   - Polls `http://127.0.0.1:8080/api/wallet/balance` up to **65 times** (every 3s = ~195s) expecting `401` or `200`, printing `journalctl -u casinocore -n 40` on failure.
   - Runs a final public HTTPS smoke check against `https://cherrys-casino.work.gd/` (`200`) and `https://cherrys-casino.work.gd/api/wallet/balance` (`401` or `200`).

---

## 9. Real-World DevOps & CI/CD Catches We Hit

1. **`scp -r` Nested Directory Gotcha:** If `~/casino/frontend-dist` already exists on the VPS, `scp -r casino-frontend/dist ...:~/casino/frontend-dist` copies files into `~/casino/frontend-dist/dist/` instead of overwriting `frontend-dist/`. Always `rm -rf` the staging directory first (as `ci-cd.yml` does with `frontend-dist-new`).
2. **JDK 17 Surefire Crash (`-XX:+EnableDynamicAgentLoading`):** `pom.xml` configured Maven Surefire with `-XX:+EnableDynamicAgentLoading` (a JDK 21+ flag for Mockito/ByteBuddy). On GitHub Actions' JDK 17 runner, the JVM refused to start! Fixed by prepending `-XX:+IgnoreUnrecognizedVMOptions` in [pom.xml](file:///Users/charancherry/dev/ccWorkSpace/Casino/pom.xml#L95) (commit `84d9c1b`).
3. **Lombok Duplicate `@NoArgsConstructor` on JDK 17:** `GameSeed.java` and `WalletTransaction.java` had both an explicit no-arg constructor and Lombok's `@NoArgsConstructor`, which failed `javac` in CI on JDK 17. Fixed by removing the redundant `@NoArgsConstructor` annotations (commit `3b7021e`).
4. **1 GB VPS Startup Timeout:** Cold-starting Spring Boot + Flyway on a 1 vCPU / 1 GB `E2.1.Micro` took longer than 45 × 3s (`135s`), so we extended the CI health-check loop to `65` iterations (`~195s`) in commit `84d9c1b`.

---

## 10. Build-It-Alone Blueprint (Zero to Production HTTPS)

1. **Provision VPS & Swap:** Launch Ubuntu 24.04 on OCI (`E2.1.Micro` or `A1.Flex`), SSH in, and create the 4 GB `/swapfile` with `vm.swappiness=10`.
2. **Open Dual Firewalls:** Allow TCP `22`, `80`, `443` in OCI VCN Security List, then insert `ACCEPT` for `80` and `443` **above** `REJECT` in `iptables` and run `sudo netfilter-persistent save`.
3. **Start Backing Services:** Install Docker, Nginx, Certbot, and Java 17; run `docker compose up -d` for Postgres, Redis, and RabbitMQ bound to `127.0.0.1` with memory caps.
4. **Configure `systemd`:** Create `/etc/systemd/system/casinocore.service` with `SPRING_PROFILES_ACTIVE=prod` and `-Xms128m -Xmx300m -XX:+UseSerialGC`, then `sudo systemctl enable --now casinocore`.
5. **Configure Nginx & Certbot:** Point DNS `A` record to the VPS IP, configure `/etc/nginx/sites-available/casinocore` (`try_files $uri /index.html;`, `/api/`, `/ws/` upgrade headers, `/api/admin/` `403`), and run `sudo certbot --nginx -d <your-domain> --redirect`.
6. **Enable CI/CD:** Add `VPS_HOST`, `VPS_USER`, and `VPS_SSH_KEY` to GitHub Repository Secrets and push to `main` to trigger automated test, build, deploy, and HTTPS smoke verification.
