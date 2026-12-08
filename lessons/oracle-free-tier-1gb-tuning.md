# Running a Full-Stack Distributed App on 1 GB RAM (Oracle Free Tier `VM.Standard.E2.1.Micro`)

## 1. The Problem: Why 1 GB RAM Crashes by Default
In single-availability-domain Free Tier regions (such as `ap-hyderabad-1`), Oracle Cloud's Ampere `VM.Standard.A1.Flex` is often out of capacity, leaving `VM.Standard.E2.1.Micro` (1 OCPU, 1 GB RAM, 46.6 GB SSD).

Running **PostgreSQL + Redis + RabbitMQ + Spring Boot + Nginx** on 1 GB RAM without tuning fails for two reasons:
1. **Compilation Spikes:** `./mvnw package` and `npm run build` routinely spike to 1.5–2 GB RAM.
2. **Default JVM & Service Overheads:** Java's default G1GC and unbounded container memory limits push total usage past 1 GB, triggering the Linux **OOM Killer** (which abruptly terminates `java` or `postgres`).

---

## 2. The 4-Part Engineering Solution

### Part 1 — Add a 4 GB Swapfile on SSD
Use 4 GB of the 46.6 GB boot volume as disk-backed overflow memory, with `vm.swappiness=10` so Linux keeps active pages in RAM and only swaps cold pages:
```bash
sudo fallocate -l 4G /swapfile
sudo chmod 600 /swapfile
sudo mkswap /swapfile
sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
echo 'vm.swappiness=10' | sudo tee -a /etc/sysctl.conf
sudo sysctl -p
```

### Part 2 — Offload Builds (`Build on Mac / CI, Run on VPS`)
Treat the 1 GB VPS strictly as a **runtime host**, not a build machine:
- Build the Spring Boot fat JAR (`./mvnw -DskipTests package`) and Vite bundle (`npm run build`) on your Mac or in GitHub Actions.
- Upload (`scp`) only `target/core-0.0.1-SNAPSHOT.jar` and `casino-frontend/dist/` to the VPS.

### Part 3 — Cap JVM & Backing Service Memory (~650–750 MB Steady State)
- **Spring Boot JVM:** Use `-Xms128m -Xmx300m -XX:+UseSerialGC` (`SerialGC` avoids multi-thread GC metadata overhead on a 1 vCPU VM).
- **Redis:** Cap with `--maxmemory 64mb --maxmemory-policy allkeys-lru`.
- **PostgreSQL:** Keep `shared_buffers=128MB` for single-node workloads.
- **RabbitMQ:** Keep `vm_memory_high_watermark.absolute = 192MB`.

### Part 4 — Host Nginx as Static Server + Reverse Proxy
Nginx uses ~10 MB RAM to:
- Serve `casino-frontend/dist/` directly from `/var/www/casinocore`.
- Proxy `/api/` and `/ws/` (with WebSocket `Upgrade` headers) to `127.0.0.1:8080`.
- Terminate Let's Encrypt HTTPS (`certbot --nginx`) on port `443`.
