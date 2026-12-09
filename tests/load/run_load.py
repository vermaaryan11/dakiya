"""Runs the k6 load test (events.js) several times and reports the middle run.

Standard library only. Needs the Compose stack running.

Example:
    python tests/load/run_load.py --rate 100 --delay-ms 200 --runs 3 --label v0-direct

For each run it prints one RESULT line and saves k6's full JSON summary in
tests/load/output/. The "middle" run is the one with the median p95.

With --e2e (Dakiya only, not v0-direct), after each run it also waits until the sender's
backlog is empty (nothing PENDING, QUEUED or SENDING) and records:
  backlog_clear_s   seconds from the end of the k6 run until the backlog was empty
  e2e_p50_ms/p95_ms created_at -> delivered_at of this run's deliveries (database clock)
The admin token is read from .env and never printed. The API key is passed to the k6
container through an environment variable, never on the command line.
"""
import argparse
import json
import os
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LOAD_DIR = ROOT / "tests" / "load"
OUT_DIR = LOAD_DIR / "output"
K6_IMAGE = "grafana/k6:1.8.3"
# 127.0.0.1, not "localhost": on Windows "localhost" tries ::1 first and waits about 2 s per call.
API = "http://127.0.0.1:8080"
RECEIVER = "http://127.0.0.1:9090"
COMPOSE = ["docker", "compose", "-f", str(ROOT / "compose.yml")]
BACKLOG_LIMIT_SECONDS = 1800


def read_env(name):
    for line in (ROOT / ".env").read_text().splitlines():
        if line.startswith(name + "="):
            return line.split("=", 1)[1].strip()
    sys.exit(f"{name} missing from .env")


def call(method, url, body=None, headers=None, timeout=30):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers=headers or {})
    if data is not None:
        req.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        text = resp.read().decode()
        return json.loads(text) if text else None


def wait_healthy(seconds=180):
    deadline = time.time() + seconds
    while time.time() < deadline:
        try:
            if call("GET", API + "/actuator/health").get("status") == "UP":
                return
        except Exception:
            pass
        time.sleep(1)
    sys.exit("API is not healthy")


def setup_sender(delay_ms):
    call("POST", RECEIVER + "/reset")
    call("PUT", RECEIVER + "/control", {"mode": "HEALTHY", "delayMs": delay_ms})
    admin = {"X-Admin-Token": read_env("DAKIYA_ADMIN_TOKEN")}
    app = call("POST", API + "/admin/applications", {"name": f"load-{int(time.time())}"}, admin)
    key = app["apiKey"]
    call("POST", API + "/v1/endpoints",
         {"url": "http://receiver-sim:9090/hook", "eventTypes": ["payment.success"]},
         {"Authorization": "Bearer " + key})
    return key, app["id"]


def wait_for_backlog(api_key):
    """Seconds until this sender has nothing PENDING, QUEUED or SENDING."""
    start = time.time()
    auth = {"Authorization": "Bearer " + api_key}
    while time.time() - start < BACKLOG_LIMIT_SECONDS:
        try:
            s = call("GET", API + "/v1/deliveries/summary", headers=auth)
            if s["PENDING"] + s["QUEUED"] + s["SENDING"] == 0:
                return round(time.time() - start, 1), s
        except Exception:
            pass
        time.sleep(0.5)
    sys.exit("backlog did not clear in time")


def end_to_end(app_id):
    """p50 and p95 of created_at -> delivered_at for one sender, from PostgreSQL."""
    sql = ("SELECT round(percentile_cont(0.5) WITHIN GROUP (ORDER BY ms)::numeric, 1), "
           "round(percentile_cont(0.95) WITHIN GROUP (ORDER BY ms)::numeric, 1), count(ms) "
           "FROM (SELECT extract(epoch FROM delivered_at - created_at) * 1000 AS ms "
           f"FROM deliveries WHERE application_id = '{app_id}' AND status = 'DELIVERED') x")
    out = subprocess.run(COMPOSE + ["exec", "-T", "postgres", "psql", "-U", "dakiya", "-d", "dakiya",
                                    "-At", "-F", ",", "-c", sql],
                         capture_output=True, text=True, check=True).stdout.strip()
    p50, p95, delivered = out.split(",")
    return float(p50), float(p95), int(delivered)


def run_k6(api_key, rate, duration, network, label, run_no):
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    out_name = f"{label}-rate{rate}-run{run_no}.json"
    env = dict(os.environ, API_KEY=api_key)
    cmd = ["docker", "run", "--rm", "--network", network,
           "-v", f"{LOAD_DIR}:/scripts:ro", "-v", f"{OUT_DIR}:/out",
           "-e", "API_KEY", "-e", "BASE_URL=http://app-api:8080",
           "-e", f"RATE={rate}", "-e", f"DURATION={duration}",
           "-e", f"RUN_ID={label}-{int(time.time())}-{run_no}",
           "-e", f"OUT=/out/{out_name}",
           K6_IMAGE, "run", "--quiet", "/scripts/events.js"]
    proc = subprocess.run(cmd, env=env, capture_output=True, text=True)
    for line in proc.stdout.splitlines():
        if line.startswith("RESULT "):
            return json.loads(line[len("RESULT "):])
    print(proc.stdout[-2000:], proc.stderr[-2000:], file=sys.stderr)
    sys.exit("k6 did not print a RESULT line")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--rate", type=int, required=True)
    parser.add_argument("--delay-ms", type=int, default=200)
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--duration", default="60s")
    parser.add_argument("--label", default="run")
    parser.add_argument("--network", default="dakiya_default")
    parser.add_argument("--e2e", action="store_true",
                        help="Dakiya only: also wait for the backlog and measure end-to-end time")
    args = parser.parse_args()

    wait_healthy()
    label = f"{args.label}-delay{args.delay_ms}"
    results = []
    for run_no in range(1, args.runs + 1):
        key, app_id = setup_sender(args.delay_ms)
        result = run_k6(key, args.rate, args.duration, args.network, label, run_no)
        result["run"] = run_no
        if args.e2e:
            result["backlog_clear_s"], summary = wait_for_backlog(key)
            result["dead"] = summary["DEAD"]
            result["e2e_p50_ms"], result["e2e_p95_ms"], result["delivered"] = end_to_end(app_id)
        results.append(result)
        print("RESULT", json.dumps(result), flush=True)
        time.sleep(5)  # let in-flight requests finish before the next run

    by_p95 = sorted(results, key=lambda r: r["p95_ms"])
    middle = by_p95[len(by_p95) // 2]
    print("MIDDLE", json.dumps(middle), flush=True)
    (OUT_DIR / f"{label}-rate{args.rate}-all.json").write_text(json.dumps(results, indent=2))


if __name__ == "__main__":
    main()
