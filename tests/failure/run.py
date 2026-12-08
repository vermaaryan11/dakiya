"""Dakiya failure tests: break something on purpose and prove no accepted message is lost.

Standard library only.

    python tests/failure/run.py --test 1      run one test
    python tests/failure/run.py --all         run all five

Each test:
  a. makes sure the stack runs with the FAST profile and is healthy
  b. resets receiver-sim and creates a NEW application and endpoint
  c. sends events, remembering the event ID of every 202 reply
  d. breaks something with docker compose
  e. repairs it (in a finally block, so nothing stays broken)
  f. waits until nothing is PENDING, QUEUED or SENDING (at most 10 minutes)
  g. compares: missing = accepted IDs - received IDs
  h. prints PASS or FAIL and saves JSON in tests/failure/output/

A test passes only if missing = 0, DEAD = 0 and its own condition holds.
The admin token is read from .env and never printed.
"""
import argparse
import json
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUT_DIR = ROOT / "tests" / "failure" / "output"
# 127.0.0.1, not "localhost": on Windows "localhost" tries ::1 first and waits about 2 s per call.
API = "http://127.0.0.1:8080"
RECEIVER = "http://127.0.0.1:9090"
COMPOSE = ["docker", "compose", "-f", str(ROOT / "compose.yml"), "-f", str(ROOT / "compose.fast.yml")]
SETTLE_LIMIT_SECONDS = 600


# ---------------------------------------------------------------- helpers

def log(message):
    print(f"[{datetime.now():%H:%M:%S}] {message}", flush=True)


def read_env(name):
    for line in (ROOT / ".env").read_text().splitlines():
        if line.startswith(name + "="):
            return line.split("=", 1)[1].strip()
    sys.exit(f"{name} missing from .env")


def http(method, url, body=None, headers=None, timeout=15):
    """Returns (status, parsed JSON or None). Network errors give status 0."""
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers=headers or {})
    if data is not None:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            text = resp.read().decode()
            return resp.status, (json.loads(text) if text else None)
    except urllib.error.HTTPError as e:
        return e.code, None
    except Exception:
        return 0, None


def compose(*args):
    log("docker compose " + " ".join(args))
    subprocess.run(COMPOSE + list(args), check=True, capture_output=True, text=True)


def ensure_fast_stack():
    compose("up", "-d", "--wait")
    profiles = subprocess.run(COMPOSE + ["exec", "-T", "app-worker", "printenv", "SPRING_PROFILES_ACTIVE"],
                              capture_output=True, text=True).stdout.strip()
    if "fast" not in profiles:
        sys.exit("app-worker is not running the fast profile")
    wait_until(lambda: http("GET", API + "/actuator/health")[0] == 200, 180, "API healthy")


def wait_until(condition, seconds, what):
    deadline = time.time() + seconds
    while time.time() < deadline:
        if condition():
            return True
        time.sleep(1)
    raise TimeoutError(f"timed out waiting for: {what}")


def receiver_control(mode, delay_ms=0):
    http("PUT", RECEIVER + "/control", {"mode": mode, "delayMs": delay_ms})


class Sender:
    """A new application with one endpoint pointing at receiver-sim."""

    def __init__(self, name):
        admin = {"X-Admin-Token": read_env("DAKIYA_ADMIN_TOKEN")}
        status, app = http("POST", API + "/admin/applications", {"name": name}, admin)
        if status != 201:
            sys.exit(f"could not create application (status {status})")
        self.auth = {"Authorization": "Bearer " + app["apiKey"]}
        status, _ = http("POST", API + "/v1/endpoints",
                         {"url": "http://receiver-sim:9090/hook", "eventTypes": ["payment.success"]}, self.auth)
        if status != 201:
            sys.exit(f"could not create endpoint (status {status})")
        self.accepted = set()
        self.replies = []  # (sent_at, replied_at, status)
        self.lock = threading.Lock()
        self.run_id = uuid.uuid4().hex[:8]

    def send_one(self, n):
        sent_at = time.time()
        status, body = http("POST", API + "/v1/events",
                            {"type": "payment.success", "data": {"n": n}},
                            dict(self.auth, **{"Idempotency-Key": f"ft-{self.run_id}-{n}"}), timeout=30)
        replied_at = time.time()
        with self.lock:
            self.replies.append((sent_at, replied_at, status))
            if status == 202:
                self.accepted.add(body["eventId"])

    def send_burst(self, count, threads=32):
        with ThreadPoolExecutor(threads) as pool:
            list(pool.map(self.send_one, range(count)))

    def send_at_rate(self, per_second, seconds):
        """Sends at a steady rate for the given time."""
        start = time.time()
        n = 0
        with ThreadPoolExecutor(64) as pool:
            while time.time() - start < seconds:
                due = int((time.time() - start) * per_second)
                while n < due:
                    pool.submit(self.send_one, n)
                    n += 1
                time.sleep(0.01)

    def summary(self):
        status, body = http("GET", API + "/v1/deliveries/summary", headers=self.auth)
        return body if status == 200 else None

    def settled(self):
        s = self.summary()
        return s is not None and s["PENDING"] + s["QUEUED"] + s["SENDING"] == 0


def result(test_no, name, sender, started, condition_ok, condition_text, extra=None):
    received_ids = set(http("GET", RECEIVER + "/received-ids")[1] or [])
    stats = http("GET", RECEIVER + "/stats")[1] or {}
    summary = sender.summary() or {}
    missing = sender.accepted - received_ids
    passed = not missing and summary.get("DEAD", 0) == 0 and condition_ok
    report = {
        "test": test_no,
        "name": name,
        "result": "PASS" if passed else "FAIL",
        "accepted": len(sender.accepted),
        "received": len(received_ids & sender.accepted),
        "missing": len(missing),
        "repeats": stats.get("repeats"),
        "dead": summary.get("DEAD"),
        "seconds": round(time.time() - started, 1),
        "condition": condition_text,
        "condition_met": condition_ok,
        "finished_at": datetime.now().isoformat(timespec="seconds"),
    }
    if extra:
        report.update(extra)
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    out = OUT_DIR / f"test{test_no}-{datetime.now():%Y%m%d-%H%M%S}.json"
    out.write_text(json.dumps(report, indent=2))
    log(f"{report['result']}  test {test_no} ({name}): accepted={report['accepted']} "
        f"received={report['received']} missing={report['missing']} repeats={report['repeats']} "
        f"dead={report['dead']} time={report['seconds']}s  condition: {condition_text} -> {condition_ok}")
    return report


def settle(sender):
    log("waiting until nothing is PENDING, QUEUED or SENDING")
    wait_until(sender.settled, SETTLE_LIMIT_SECONDS, "deliveries to settle")


def prepare(name):
    ensure_fast_stack()
    http("POST", RECEIVER + "/reset")
    return Sender(name), time.time()


# ---------------------------------------------------------------- the five tests

def test1():
    """Receiver goes down: DOWN, send 1,000 events, HEALTHY after 20 seconds."""
    sender, started = prepare("ft-receiver-down")
    receiver_control("DOWN")
    try:
        down_at = time.time()
        sender.send_burst(1000)
        log(f"sent 1000 events; {len(sender.accepted)} accepted")
        time.sleep(max(0, 20 - (time.time() - down_at)))
    finally:
        receiver_control("HEALTHY")
    settle(sender)
    received = set(http("GET", RECEIVER + "/received-ids")[1] or [])
    ok = len(sender.accepted) == 1000 and sender.accepted <= received
    return result(1, "receiver goes down", sender, started, ok, "all 1,000 unique IDs arrive")


def test2():
    """Worker is killed while deliveries are SENDING."""
    sender, started = prepare("ft-worker-killed")
    receiver_control("HEALTHY", 1000)
    saw_sending = False
    try:
        sender.send_burst(300)
        log(f"sent 300 events; {len(sender.accepted)} accepted")
        wait_until(lambda: (sender.summary() or {}).get("SENDING", 0) > 0, 60, "some deliveries SENDING")
        sending_at_kill = sender.summary()["SENDING"]
        saw_sending = sending_at_kill > 0
        log(f"{sending_at_kill} deliveries SENDING; killing the worker")
        compose("kill", "app-worker")
        time.sleep(5)
    finally:
        compose("start", "app-worker")
    settle(sender)
    return result(2, "worker is killed", sender, started, saw_sending,
                  "at least one delivery was SENDING when the worker was killed",
                  {"sending_at_kill": sending_at_kill if saw_sending else 0})


class Outage(threading.Thread):
    """Stops a service at `at` seconds and starts it again `duration` seconds later.

    Runs in its own thread so that sending never pauses while docker compose works.
    window["from"] is when the stop command finished; window["to"] is just before start.
    """

    def __init__(self, service, at, duration):
        super().__init__(daemon=True)
        self.service, self.at, self.duration = service, at, duration
        self.window = {}
        self.begin = time.time()

    def run(self):
        time.sleep(self.at)
        try:
            compose("stop", self.service)
            self.window["from"] = time.time()
            time.sleep(self.duration)
        finally:
            self.window.setdefault("from", time.time())
            self.window["to"] = time.time()
            compose("start", self.service)


def replies_during(sender, window):
    """Statuses of replies RECEIVED while the service was stopped.

    Reply time, not send time: a request sent just before the restart may wait for a
    database connection, get one after the restart, save the event and rightly reply 202.
    """
    return [s for (_, replied, s) in sender.replies if window["from"] <= replied < window["to"]]


def test3():
    """Kafka stops for 60 seconds while events keep arriving."""
    sender, started = prepare("ft-kafka-stops")
    receiver_control("HEALTHY")
    outage = Outage("kafka", at=15, duration=60)
    outage.start()
    try:
        sender.send_at_rate(20, 90)
    finally:
        outage.join()
    in_window = replies_during(sender, outage.window)
    ok = len(in_window) > 0 and all(s == 202 for s in in_window)
    log(f"requests while Kafka was stopped: {len(in_window)}, all 202: {ok}")
    compose("up", "-d", "--wait")
    settle(sender)
    return result(3, "kafka stops", sender, started, ok,
                  "the API kept replying 202 while Kafka was stopped",
                  {"requests_while_stopped": len(in_window)})


def test4():
    """PostgreSQL stops for 30 seconds while events keep arriving."""
    sender, started = prepare("ft-postgres-stops")
    receiver_control("HEALTHY")
    outage = Outage("postgres", at=15, duration=30)
    outage.start()
    try:
        sender.send_at_rate(20, 60)
    finally:
        outage.join()
    in_window = replies_during(sender, outage.window)
    ok = len(in_window) > 0 and all(s != 202 for s in in_window)
    log(f"requests while PostgreSQL was stopped: {len(in_window)}, none got 202: {ok}")
    compose("up", "-d", "--wait")
    wait_until(lambda: http("GET", API + "/actuator/health")[0] == 200, 180, "API healthy")
    settle(sender)
    return result(4, "postgresql stops", sender, started, ok,
                  "while PostgreSQL was stopped the API never replied 202",
                  {"requests_while_stopped": len(in_window),
                   "statuses_while_stopped": sorted(set(in_window))})


def test5():
    """The reply is lost: the receiver keeps the message but our call times out."""
    sender, started = prepare("ft-lose-reply")
    receiver_control("LOSE_REPLY")
    try:
        sender.send_burst(50)
        log(f"sent 50 events; {len(sender.accepted)} accepted")
        settle(sender)
    finally:
        receiver_control("HEALTHY")
    hits = http("GET", RECEIVER + "/hits")[1] or {}
    ok = len(sender.accepted) == 50 and len(hits) == 50 and all(hits.get(i, 0) >= 2 for i in sender.accepted)
    return result(5, "the reply is lost", sender, started, ok,
                  "every ID arrived at least twice, with exactly 50 unique IDs",
                  {"min_hits_per_id": min(hits.values()) if hits else 0})


TESTS = {1: test1, 2: test2, 3: test3, 4: test4, 5: test5}


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--test", type=int, choices=sorted(TESTS))
    group.add_argument("--all", action="store_true")
    args = parser.parse_args()

    numbers = sorted(TESTS) if args.all else [args.test]
    reports = []
    for n in numbers:
        try:
            reports.append(TESTS[n]())
        except Exception as e:  # a crash in the test itself counts as a failure
            log(f"FAIL  test {n}: {e}")
            reports.append({"test": n, "result": "FAIL", "error": str(e)})
    passed = sum(r["result"] == "PASS" for r in reports)
    log(f"{passed} of {len(reports)} tests passed")
    sys.exit(0 if passed == len(reports) else 1)


if __name__ == "__main__":
    main()
