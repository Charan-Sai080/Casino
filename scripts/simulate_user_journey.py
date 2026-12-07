#!/usr/bin/env python3
"""
Deterministic end-to-end user-journey & edge-case simulator for CasinoCore.
Exercises every backend state machine, concurrency guard, idempotency rule,
WebSocket auth handshake, Provably Fair commit-reveal, RabbitMQ async worker,
observability metric, and rate-limiter against the live Docker stack.
"""

import base64
import hashlib
import http.cookiejar
import json
import os
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor

PORT = int(os.environ.get("CASINO_SIM_PORT", "8085"))
BASE_URL = f"http://localhost:{PORT}"
JAR_PATH = os.environ.get("CASINO_JAR", "target/core-0.0.1-SNAPSHOT.jar")
ADMIN_KEY = os.environ.get("CASINO_ADMIN_KEY", "casinocore-admin-dev")


class SimulationReport:
    def __init__(self):
        self.results = []

    def check(self, group, name, passed, detail=""):
        status = "PASS" if passed else "FAIL"
        self.results.append((group, name, status, detail))
        mark = "✓" if passed else "✗"
        print(f"  [{mark}] {group} :: {name}" + (f" -> {detail}" if detail else ""))
        if not passed:
            raise AssertionError(f"FAILED: {group} :: {name} ({detail})")

    def summary(self):
        total = len(self.results)
        passed = sum(1 for r in self.results if r[2] == "PASS")
        print("\n=== DETERMINISTIC SIMULATION REPORT ===")
        print(f"Total Checks: {total} | Passed: {passed} | Failed: {total - passed}")
        return passed == total


def wait_for_docker():
    for _ in range(30):
        pg = subprocess.run(["docker", "exec", "casino_postgres", "pg_isready", "-U", "casino", "-d", "casinocore"], capture_output=True)
        rd = subprocess.run(["docker", "exec", "casino_redis", "redis-cli", "ping"], capture_output=True, text=True)
        rmq = subprocess.run(["docker", "exec", "casino_rabbitmq", "rabbitmq-diagnostics", "-q", "ping"], capture_output=True)
        if pg.returncode == 0 and "PONG" in rd.stdout and rmq.returncode == 0:
            return
        time.sleep(1)
    raise RuntimeError("Docker containers (postgres, redis, rabbitmq) are not ready. Run: docker compose up -d")


def new_client():
    cj = http.cookiejar.CookieJar()
    return urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj)), cj


def http_req(opener, method, path, body=None, headers=None):
    url = BASE_URL + path
    data = json.dumps(body).encode("utf-8") if body is not None else None
    hdrs = dict(headers or {})
    if body is not None:
        hdrs.setdefault("Content-Type", "application/json")
    request = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    try:
        with opener.open(request, timeout=10) as resp:
            return resp.status, dict(resp.headers), resp.read().decode("utf-8")
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read().decode("utf-8")


def raw_ws_upgrade(cookie_header=None):
    key = base64.b64encode(os.urandom(16)).decode("ascii")
    lines = [
        "GET /ws/casino HTTP/1.1",
        f"Host: localhost:{PORT}",
        "Upgrade: websocket",
        "Connection: Upgrade",
        f"Sec-WebSocket-Key: {key}",
        "Sec-WebSocket-Version: 13",
    ]
    if cookie_header:
        lines.append(f"Cookie: {cookie_header}")
    payload = ("\r\n".join(lines) + "\r\n\r\n").encode("ascii")
    with socket.create_connection(("localhost", PORT), timeout=5) as sock:
        sock.sendall(payload)
        resp = sock.recv(4096).decode("utf-8", errors="replace")
        status_line = resp.splitlines()[0] if resp else ""
        return status_line


def main():
    report = SimulationReport()
    print("Checking Docker infrastructure (Postgres, Redis, RabbitMQ)...")
    wait_for_docker()

    if not os.path.exists(JAR_PATH):
        raise RuntimeError(f"JAR not found at {JAR_PATH}. Run: mvn package -DskipTests")

    log_path = "/tmp/casinocore-sim.log"
    log_file = open(log_path, "w")
    proc = subprocess.Popen(
        ["java", "-jar", JAR_PATH, f"--server.port={PORT}"],
        stdout=log_file,
        stderr=subprocess.STDOUT,
    )

    try:
        ready = False
        anon_opener, _ = new_client()
        for _ in range(45):
            if proc.poll() is not None:
                raise RuntimeError(f"Spring Boot exited early ({proc.returncode}). Check {log_path}")
            try:
                st, _, _ = http_req(anon_opener, "GET", "/api/metrics/prometheus")
                if st == 200:
                    ready = True
                    break
            except Exception:
                pass
            time.sleep(1)
        if not ready:
            raise RuntimeError(f"Spring Boot did not become ready on port {PORT}")
        print(f"Spring Boot live on {BASE_URL}\n")

        # 1. AUTH & SESSION EDGE CASES
        print("[1/8] Session & Auth Edge Cases")
        for path, method in [
            ("/api/wallet/balance", "GET"),
            ("/api/fairness/seeds/active", "GET"),
            ("/api/games/dice/history", "GET"),
            ("/api/games/blackjack/rounds/active", "GET"),
            ("/api/stats/me", "GET"),
            ("/api/audit/events", "GET"),
        ]:
            st, _, _ = http_req(anon_opener, method, path)
            report.check("Auth", f"Unauthenticated {method} {path} -> 401", st == 401, f"status={st}")

        st, _, _ = http_req(anon_opener, "GET", "/api/admin/overview")
        report.check("Auth", "Missing X-Admin-Key -> 401", st == 401, f"status={st}")
        st, _, _ = http_req(anon_opener, "GET", "/api/admin/overview", headers={"X-Admin-Key": "wrong-key"})
        report.check("Auth", "Wrong X-Admin-Key -> 401", st == 401, f"status={st}")

        opener, cj = new_client()
        st, hdrs, raw = http_req(opener, "POST", "/api/sessions")
        sess = json.loads(raw)
        report.check("Session", "POST /api/sessions creates account", st == 200 and "account_id" in sess, sess.get("account_id"))
        report.check("Observability", "X-Correlation-ID echoed", "X-Correlation-ID" in hdrs or "x-correlation-id" in {k.lower(): v for k, v in hdrs.items()})
        account_id = sess["account_id"]

        st, _, raw = http_req(opener, "GET", "/api/wallet/balance")
        report.check("Session", "Starter balance is 10000.0000", st == 200 and float(raw) == 10000.0, f"balance={raw}")

        st, _, raw = http_req(opener, "POST", "/api/sessions")
        report.check("Session", "Repeat POST /api/sessions preserves existing session", st == 200 and json.loads(raw)["message"] == "Session already exists")

        # 2. WALLET & CONCURRENT DOUBLE-SPEND CONTENTION
        print("\n[2/8] Wallet Validation, Idempotency & Concurrent Double-Spend")
        st, _, _ = http_req(opener, "POST", "/api/wallet/transactions", {"amount": -10, "type": "DEPOSIT"})
        report.check("Wallet", "Negative amount rejected (400)", st == 400, f"status={st}")
        st, _, _ = http_req(opener, "POST", "/api/wallet/transactions", {"amount": 999999, "type": "WITHDRAWAL"}, {"Idempotency-Key": f"wd-{uuid.uuid4()}"})
        report.check("Wallet", "Overdraft withdrawal rejected (400)", st == 400, f"status={st}")

        dep_key = f"dep-{uuid.uuid4()}"
        st1, _, b1 = http_req(opener, "POST", "/api/wallet/transactions", {"amount": 100.00, "type": "DEPOSIT"}, {"Idempotency-Key": dep_key})
        st2, _, b2 = http_req(opener, "POST", "/api/wallet/transactions", {"amount": 100.00, "type": "DEPOSIT"}, {"Idempotency-Key": dep_key})
        report.check("Wallet", "Deposit + Idempotency replay", st1 == 200 and st2 == 200 and float(b1) == 10100.0 and float(b2) == 10100.0, f"b1={b1}, b2={b2}")

        cookie_header = "; ".join(f"{c.name}={c.value}" for c in cj)

        def concurrent_bet(idx):
            # Use raw headers with same SESSION cookie on isolated HTTP opener
            o = urllib.request.build_opener()
            return http_req(
                o,
                "POST",
                "/api/wallet/transactions",
                {"amount": 1500.00, "type": "BET"},
                {"Cookie": cookie_header, "Idempotency-Key": f"race-{idx}-{uuid.uuid4()}"},
            )[0]

        with ThreadPoolExecutor(max_workers=10) as pool:
            statuses = list(pool.map(concurrent_bet, range(10)))
        ok_count = sum(1 for s in statuses if s == 200)
        fail_count = sum(1 for s in statuses if s == 400)
        st, _, bal_after_race = http_req(opener, "GET", "/api/wallet/balance")
        report.check("Concurrency", "10 concurrent 1500 bets on 10100 balance -> 6 win, 4 fail, bal=1100", ok_count == 6 and fail_count == 4 and float(bal_after_race) == 1100.0, f"statuses={statuses}, bal={bal_after_race}")

        # Top up back to 10000.00 for game simulations
        st, _, bal_topup = http_req(opener, "POST", "/api/wallet/transactions", {"amount": 8900.00, "type": "DEPOSIT"}, {"Idempotency-Key": f"topup-{uuid.uuid4()}"})
        report.check("Wallet", "Restored balance to 10000.00", st == 200 and float(bal_topup) == 10000.0)

        # 3. DICE EDGE CASES & GAMEPLAY
        print("\n[3/8] Dice Validation, Idempotency & History")
        st, _, _ = http_req(opener, "POST", "/api/games/dice/bet", {"betAmount": 10, "target": 50, "condition": "UNDER"})
        report.check("Dice", "Missing Idempotency-Key -> 400", st == 400, f"status={st}")
        st, _, _ = http_req(opener, "POST", "/api/games/dice/bet", {"betAmount": 10, "target": 50, "condition": "UNDER"}, {"Idempotency-Key": "   "})
        report.check("Dice", "Blank Idempotency-Key -> 400", st == 400, f"status={st}")
        st, _, _ = http_req(opener, "POST", "/api/games/dice/bet", {"betAmount": 10, "target": 0.99, "condition": "UNDER"}, {"Idempotency-Key": f"d-{uuid.uuid4()}"})
        report.check("Dice", "Target < 1.00 -> 400", st == 400, f"status={st}")
        st, _, _ = http_req(opener, "POST", "/api/games/dice/bet", {"betAmount": 10, "target": 98.01, "condition": "OVER"}, {"Idempotency-Key": f"d-{uuid.uuid4()}"})
        report.check("Dice", "Target > 98.00 -> 400", st == 400, f"status={st}")
        st, _, _ = http_req(opener, "POST", "/api/games/dice/bet", {"betAmount": 1.12345, "target": 50, "condition": "UNDER"}, {"Idempotency-Key": f"d-{uuid.uuid4()}"})
        report.check("Dice", "Bet >4 decimals -> 400", st == 400, f"status={st}")
        st, _, _ = http_req(opener, "POST", "/api/games/dice/bet", {"betAmount": 999999, "target": 50, "condition": "UNDER"}, {"Idempotency-Key": f"d-{uuid.uuid4()}"})
        report.check("Dice", "Insufficient funds -> 400", st == 400, f"status={st}")

        dk1 = f"dice-under-{uuid.uuid4()}"
        st, _, d_raw1 = http_req(opener, "POST", "/api/games/dice/bet", {"betAmount": 50.00, "target": 50.00, "condition": "UNDER"}, {"Idempotency-Key": dk1})
        st_rep, _, d_raw2 = http_req(opener, "POST", "/api/games/dice/bet", {"betAmount": 50.00, "target": 50.00, "condition": "UNDER"}, {"Idempotency-Key": dk1})
        dice_bet = json.loads(d_raw1)
        report.check("Dice", "UNDER bet + Idempotency replay", st == 200 and st_rep == 200 and d_raw1 == d_raw2, f"roll={dice_bet['rollResult']}, won={dice_bet['won']}")

        st, _, d_over_raw = http_req(opener, "POST", "/api/games/dice/bet", {"betAmount": 25.00, "target": 50.00, "condition": "OVER"}, {"Idempotency-Key": f"dice-over-{uuid.uuid4()}"})
        report.check("Dice", "OVER bet succeeds", st == 200, f"roll={json.loads(d_over_raw)['rollResult']}")

        st, _, hist_raw = http_req(opener, "GET", "/api/games/dice/history?page=0&size=10")
        report.check("Dice", "History contains 2 bets", st == 200 and json.loads(hist_raw)["totalElements"] == 2)
        st, _, _ = http_req(opener, "GET", "/api/games/dice/history?page=-1&size=10")
        report.check("Dice", "Invalid pagination -> 400", st == 400)

        # 4. BLACKJACK STATE MACHINE & EDGE CASES
        print("\n[4/8] Blackjack State Machine, Hole-Card Masking & Illegal Transitions")
        st, _, _ = http_req(opener, "POST", "/api/games/blackjack/rounds", {"betAmount": 0}, {"Idempotency-Key": f"bj-{uuid.uuid4()}"})
        report.check("Blackjack", "Zero bet -> 400", st == 400)

        observed_player_turn = False
        observed_double_down = False
        completed_round_id = None
        for attempt in range(8):
            st, _, raw = http_req(opener, "POST", "/api/games/blackjack/rounds", {"betAmount": 20.00}, {"Idempotency-Key": f"bj-start-{attempt}-{uuid.uuid4()}"})
            report.check("Blackjack", f"Start round #{attempt + 1}", st == 200)
            bj = json.loads(raw)
            completed_round_id = bj["roundId"]
            if bj["state"] == "PLAYER_TURN":
                observed_player_turn = True
                report.check("Blackjack", "Hole card masked as ?? during PLAYER_TURN", bj["dealerCards"][1]["hidden"] is True and bj["dealerCards"][1]["code"] == "??")

                st_act, _, _ = http_req(opener, "GET", "/api/games/blackjack/rounds/active")
                report.check("Blackjack", "GET /rounds/active returns 200 during PLAYER_TURN", st_act == 200)

                st_dup, _, _ = http_req(opener, "POST", "/api/games/blackjack/rounds", {"betAmount": 20.00}, {"Idempotency-Key": f"bj-second-{uuid.uuid4()}"})
                report.check("Blackjack", "Starting 2nd active round rejected (409)", st_dup == 409, f"status={st_dup}")

                if attempt % 2 == 0 and not observed_double_down:
                    observed_double_down = True
                    dd_key = f"bj-dd-{uuid.uuid4()}"
                    st_dd, _, dd_raw = http_req(opener, "POST", f"/api/games/blackjack/rounds/{bj['roundId']}/actions", {"action": "DOUBLE_DOWN"}, {"Idempotency-Key": dd_key})
                    dd = json.loads(dd_raw)
                    st_dd_rep, _, dd_raw2 = http_req(opener, "POST", f"/api/games/blackjack/rounds/{bj['roundId']}/actions", {"action": "DOUBLE_DOWN"}, {"Idempotency-Key": dd_key})
                    report.check("Blackjack", "DOUBLE_DOWN settles + action replay identical", st_dd == 200 and st_dd_rep == 200 and dd_raw == dd_raw2 and dd["state"] == "COMPLETED" and dd["doubled"] is True, f"outcome={dd['outcome']}")
                else:
                    st_hit, _, hit_raw = http_req(opener, "POST", f"/api/games/blackjack/rounds/{bj['roundId']}/actions", {"action": "HIT"}, {"Idempotency-Key": f"bj-hit-{uuid.uuid4()}"})
                    hit_bj = json.loads(hit_raw)
                    report.check("Blackjack", "HIT succeeds", st_hit == 200)
                    if hit_bj["state"] == "PLAYER_TURN":
                        st_bad_dd, _, _ = http_req(opener, "POST", f"/api/games/blackjack/rounds/{bj['roundId']}/actions", {"action": "DOUBLE_DOWN"}, {"Idempotency-Key": f"bj-baddd-{uuid.uuid4()}"})
                        report.check("Blackjack", "DOUBLE_DOWN after HIT rejected (409)", st_bad_dd == 409, f"status={st_bad_dd}")
                        st_stand, _, stand_raw = http_req(opener, "POST", f"/api/games/blackjack/rounds/{bj['roundId']}/actions", {"action": "STAND"}, {"Idempotency-Key": f"bj-stand-{uuid.uuid4()}"})
                        hit_bj = json.loads(stand_raw)
                        report.check("Blackjack", "STAND completes round", st_stand == 200 and hit_bj["state"] == "COMPLETED", f"outcome={hit_bj['outcome']}")
                break

        report.check("Blackjack", "Observed PLAYER_TURN & state transitions", observed_player_turn)
        st_post, _, _ = http_req(opener, "POST", f"/api/games/blackjack/rounds/{completed_round_id}/actions", {"action": "HIT"}, {"Idempotency-Key": f"bj-post-{uuid.uuid4()}"})
        report.check("Blackjack", "Action on COMPLETED round rejected (409)", st_post == 409, f"status={st_post}")
        st_none, _, _ = http_req(opener, "GET", "/api/games/blackjack/rounds/active")
        report.check("Blackjack", "GET /rounds/active returns 204 when idle", st_none == 204, f"status={st_none}")
        st_hist, _, bj_hist_raw = http_req(opener, "GET", "/api/games/blackjack/history?page=0&size=10")
        bj_hist = json.loads(bj_hist_raw)
        report.check("Blackjack", "History returns completed round with newBalance=null", st_hist == 200 and bj_hist["totalElements"] >= 1 and bj_hist["content"][0]["newBalance"] is None)

        # 5. WEBSOCKET HANDSHAKE AUTH
        print("\n[5/8] WebSocket Handshake Security")
        ws_unauth = raw_ws_upgrade()
        report.check("WebSocket", "Unauthenticated /ws/casino upgrade rejected (401)", "401" in ws_unauth, ws_unauth)
        ws_auth = raw_ws_upgrade(cookie_header=cookie_header)
        report.check("WebSocket", "Authenticated /ws/casino upgrade succeeds (101)", "101" in ws_auth, ws_auth)

        # 6. PROVABLY FAIR COMMIT-REVEAL & VERIFY
        print("\n[6/8] Provably Fair Commit-Reveal & Verification")
        st, _, raw = http_req(opener, "GET", "/api/fairness/seeds/active")
        active_seed = json.loads(raw)
        report.check("Fairness", "Active seed hides serverSeed & tracks nonce", st == 200 and active_seed["serverSeed"] is None and active_seed["nonce"] >= 3, f"nonce={active_seed['nonce']}")

        st, _, _ = http_req(opener, "PUT", "/api/fairness/seeds/client", {"clientSeed": "   "})
        report.check("Fairness", "Blank clientSeed rejected (400)", st == 400)
        st, _, raw = http_req(opener, "PUT", "/api/fairness/seeds/client", {"clientSeed": "det-client-seed-2026"})
        report.check("Fairness", "Update clientSeed succeeds", st == 200 and json.loads(raw)["clientSeed"] == "det-client-seed-2026")

        st, _, rot_raw = http_req(opener, "POST", "/api/fairness/seeds/rotate", {})
        rot = json.loads(rot_raw)
        rev = rot["revealedSeed"]
        computed_hash = hashlib.sha256(rev["serverSeed"].encode("utf-8")).hexdigest()
        report.check("Fairness", "Rotate reveals serverSeed matching SHA-256 commitment & resets new nonce=0", st == 200 and computed_hash == rev["serverSeedHash"] and rot["activeSeed"]["nonce"] == 0)

        q_dice = urllib.parse.urlencode({
            "gameType": "DICE",
            "serverSeed": rev["serverSeed"],
            "clientSeed": dice_bet["clientSeed"],
            "nonce": dice_bet["nonce"],
        })
        st, _, ver_dice = http_req(anon_opener, "GET", f"/api/fairness/verify?{q_dice}")
        report.check("Fairness", "Public Dice verify reproduces exact roll", st == 200 and float(json.loads(ver_dice)["rollResult"]) == float(dice_bet["rollResult"]))

        q_bj = urllib.parse.urlencode({
            "gameType": "BLACKJACK",
            "serverSeed": rev["serverSeed"],
            "clientSeed": "det-client-seed-2026",
            "nonce": 0,
        })
        st, _, ver_bj = http_req(anon_opener, "GET", f"/api/fairness/verify?{q_bj}")
        deck = json.loads(ver_bj).get("deck", [])
        report.check("Fairness", "Public Blackjack verify returns 52 unique cards", st == 200 and len(deck) == 52 and len(set(deck)) == 52)

        # 7. ASYNC RABBITMQ WORKERS (OUTBOX -> STATS / LEADERBOARD / AUDIT)
        print("\n[7/8] RabbitMQ Async Workers (Stats, Leaderboard, Audit)")
        stats = None
        for _ in range(30):
            st, _, raw = http_req(opener, "GET", "/api/stats/me")
            if st == 200:
                s = json.loads(raw)
                games = {g["gameType"] for g in s["byGame"]}
                if s["totalBets"] >= 3 and {"DICE", "BLACKJACK"}.issubset(games):
                    stats = s
                    break
            time.sleep(0.25)
        report.check("AsyncWorkers", "Stats worker aggregated Dice & Blackjack", stats is not None, f"totalBets={stats['totalBets'] if stats else 0}")

        st, _, lb_raw = http_req(anon_opener, "GET", "/api/leaderboard?metric=WAGERED&limit=5")
        report.check("AsyncWorkers", "Leaderboard returns ranked entries", st == 200 and len(json.loads(lb_raw)) >= 1)

        st, _, aud_raw = http_req(opener, "GET", "/api/audit/events?page=0&size=20")
        report.check("AsyncWorkers", "Audit worker persisted scoped events", st == 200 and json.loads(aud_raw)["totalElements"] >= 3)

        # 8. OBSERVABILITY, ADMIN & RATE LIMITING
        print("\n[8/8] Observability, Admin Dashboard & Rate Limiter (429)")
        st, _, ov_raw = http_req(anon_opener, "GET", "/api/admin/overview", headers={"X-Admin-Key": ADMIN_KEY})
        ov = json.loads(ov_raw)
        report.check("Admin", "Admin overview healthy (dbUp, redisUp, dlqCount=0, outboxFailed=0)", st == 200 and ov["dbUp"] and ov["redisUp"] and ov["dlqCount"] == 0 and ov["outboxFailed"] == 0, f"outboxSent={ov['outboxSent']}")

        # Trigger rate limit on a fresh session (GAMEPLAY_WRITE = 30 / 60s)
        burst_opener, _ = new_client()
        http_req(burst_opener, "POST", "/api/sessions")
        saw_429 = False
        retry_after = None
        for i in range(35):
            st_rl, hdrs_rl, _ = http_req(
                burst_opener,
                "POST",
                "/api/games/dice/bet",
                {"betAmount": 1.00, "target": 50.00, "condition": "UNDER"},
                {"Idempotency-Key": f"rl-{i}-{uuid.uuid4()}"},
            )
            if st_rl == 429:
                saw_429 = True
                retry_after = hdrs_rl.get("Retry-After") or hdrs_rl.get("retry-after")
                break
        report.check("RateLimit", "Burst >30 bets triggers 429 + Retry-After", saw_429 and retry_after is not None, f"Retry-After={retry_after}")

        st, _, prom_raw = http_req(anon_opener, "GET", "/api/metrics/prometheus")
        report.check("Metrics", "Prometheus exposes HTTP, Bet, Outbox & RateLimit metrics", st == 200 and "casino_bets_total" in prom_raw and "casino_rate_limit_rejected_total" in prom_raw and "casino_outbox_events" in prom_raw)

        if not report.summary():
            sys.exit(1)
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            proc.kill()
        log_file.close()


if __name__ == "__main__":
    main()
