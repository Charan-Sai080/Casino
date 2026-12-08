# CasinoCore CI/CD Pipeline (GitHub Actions + Oracle Cloud VPS)

This lesson explains [ci-cd.yml](file:///Users/charancherry/dev/ccWorkSpace/Casino/.github/workflows/ci-cd.yml) and how to enable automatic testing and deployment on every `git push` to `main`.

---

## 1. How the Pipeline Works

```
git push / PR to main
   ├── backend-ci  (Java 17)  -> ./mvnw test -> ./mvnw -DskipTests package -> upload app.jar
   └── frontend-ci (Node 20)  -> npm ci -> npm run build -> upload dist/
           │
           ▼ (runs ONLY on push to main if BOTH CI jobs succeed)
        deploy
           ├── scp app.jar & frontend dist/ to Oracle VPS
           ├── git pull && sudo systemctl restart casinocore
           └── verify http://127.0.0.1:8080 & https://cherrys-casino.work.gd
```

- **Why build in GitHub Actions instead of on the VPS?** GitHub's free `ubuntu-latest` runners have 7–16 GB RAM, so Maven + Vite compile fast while your 1 GB Oracle VPS only ever runs the finished `app.jar` and static files.
- **Why `needs: [backend-ci, frontend-ci]`?** Broken code or failing tests will block deployment automatically—your live site at `https://cherrys-casino.work.gd` stays safe.

---

## 2. One-Time Setup: Add 3 GitHub Repository Secrets

1. Open your GitHub repository: **`https://github.com/Charan-Sai080/Casino`**
2. Go to **Settings** $\rightarrow$ **Secrets and variables** $\rightarrow$ **Actions** $\rightarrow$ **New repository secret**.
3. Add these **3 secrets**:

| Secret Name | Value |
|---|---|
| `VPS_HOST` | `129.225.127.28` |
| `VPS_USER` | `ubuntu` |
| `VPS_SSH_KEY` | Entire contents of `/Users/charancherry/dev/ssh-key-2026-12-08.key` |

To copy your SSH private key to the clipboard on macOS without opening it manually:
```bash
pbcopy < /Users/charancherry/dev/ssh-key-2026-12-08.key
```
Then paste (`Cmd + V`) into the `VPS_SSH_KEY` secret value box.

---

## 3. Daily Workflow After Setup

1. Make changes locally (e.g. a new game or UI tweak).
2. Run `git push origin main`.
3. Watch **GitHub $\rightarrow$ Actions**:
   - `Backend Test & Package` runs all 202+ JUnit tests.
   - `Frontend Install & Build` verifies Vite builds cleanly.
   - `Deploy to Oracle Cloud VPS` uploads the new JAR & `dist/`, restarts `casinocore.service`, and verifies `https://cherrys-casino.work.gd` returns `200`.
