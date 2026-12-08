"""Runs the k6 load test (events.js) several times and reports the middle run.

Standard library only. Needs the Compose stack running.

Example:
    python tests/load/run_load.py --rate 100 --delay-ms 200 --runs 3 --label v0-direct

For each run it prints one RESULT line and saves k6's full JSON summary in
tests/load/output/. The "middle" run is the one with the median p95.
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
API = "http://localhost:8080"
RECEIVER = "http://localhost:9090"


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
    return key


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
    args = parser.parse_args()

    wait_healthy()
    label = f"{args.label}-delay{args.delay_ms}"
    results = []
    for run_no in range(1, args.runs + 1):
        key = setup_sender(args.delay_ms)
        result = run_k6(key, args.rate, args.duration, args.network, label, run_no)
        result["run"] = run_no
        results.append(result)
        print("RESULT", json.dumps(result), flush=True)
        time.sleep(5)  # let in-flight requests finish before the next run

    by_p95 = sorted(results, key=lambda r: r["p95_ms"])
    middle = by_p95[len(by_p95) // 2]
    print("MIDDLE", json.dumps(middle), flush=True)
    (OUT_DIR / f"{label}-rate{args.rate}-all.json").write_text(json.dumps(results, indent=2))


if __name__ == "__main__":
    main()
