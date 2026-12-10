"""Dakiya live dashboard: watch the REAL system deliver, and break it on purpose.

Standard library only. Runs on your laptop next to the Compose stack.

    docker compose -f compose.yml -f compose.fast.yml up -d --build --wait
    python tests/demo/dashboard.py
    open http://127.0.0.1:8090

What it does:
  - creates its own demo sender (application + endpoint pointing at receiver-sim);
    the API key stays in this process, it is never sent to the browser or printed
  - every second reads Dakiya's delivery summary, receiver-sim's stats and the state of the
    containers, and shows them on one page
  - buttons send events, change receiver-sim's mode, kill/start the worker, stop/start Kafka
    and PostgreSQL, and replay DEAD deliveries
  - "missing" is computed like the failure tests: event IDs that got 202 minus IDs received

Safety: it listens on 127.0.0.1 only, answers only Host 127.0.0.1/localhost (stops DNS
rebinding), and every POST must carry the header X-Dashboard: 1, which another website's page
cannot send without a CORS preflight that this server never approves.
"""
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
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
# 127.0.0.1, not "localhost": on Windows "localhost" tries ::1 first and waits about 2 s per call.
API = "http://127.0.0.1:8080"
RECEIVER = "http://127.0.0.1:9090"
COMPOSE = ["docker", "compose", "-f", str(ROOT / "compose.yml")]
PORT = 8090
ALLOWED_HOSTS = {f"127.0.0.1:{PORT}", f"localhost:{PORT}"}
SERVICES = ("app-worker", "kafka", "postgres")
RECEIVER_MODES = {"HEALTHY": 0, "SLOW": 1000, "DOWN": 0, "LOSE_REPLY": 0}


def read_env(name):
    for line in (ROOT / ".env").read_text().splitlines():
        if line.startswith(name + "="):
            return line.split("=", 1)[1].strip()
    sys.exit(f"{name} missing from .env")


def http(method, url, body=None, headers=None, timeout=5):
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


def compose(*args, timeout=90):
    return subprocess.run(COMPOSE + list(args), capture_output=True, text=True, timeout=timeout)


class Demo:
    """Holds the demo sender, what was accepted, and the latest snapshot for the page."""

    def __init__(self):
        self.lock = threading.Lock()
        self.log_lines = []
        self.snapshot = {}
        self.sending = 0
        self.new_sender()

    # ------------------------------------------------------------ actions

    def log(self, message):
        line = f"{datetime.now():%H:%M:%S}  {message}"
        print(line, flush=True)
        with self.lock:
            self.log_lines = ([line] + self.log_lines)[:40]

    def new_sender(self):
        admin = {"X-Admin-Token": read_env("DAKIYA_ADMIN_TOKEN")}
        status, app = http("POST", API + "/admin/applications", {"name": f"dashboard-{datetime.now():%H%M%S}"}, admin)
        if status != 201:
            raise RuntimeError(f"could not create the demo sender (status {status}); is the stack running?")
        auth = {"Authorization": "Bearer " + app["apiKey"]}
        status, _ = http("POST", API + "/v1/endpoints",
                         {"url": "http://receiver-sim:9090/hook", "eventTypes": ["payment.success"]}, auth)
        if status != 201:
            raise RuntimeError(f"could not create the demo endpoint (status {status})")
        http("POST", RECEIVER + "/reset")
        with self.lock:
            self.auth = auth
            self.accepted = set()
            self.refused = {}
            self.run_id = uuid.uuid4().hex[:8]
            self.counter = 0
        self.log("New demo sender created; receiver-sim counters reset")

    def send(self, count):
        with self.lock:
            start = self.counter
            self.counter += count
            self.sending += count
        self.log(f"Sending {count} events")

        def one(n):
            status, body = http("POST", API + "/v1/events",
                                {"type": "payment.success", "data": {"orderId": n, "amount": 499}},
                                dict(self.auth, **{"Idempotency-Key": f"dash-{self.run_id}-{n}"}), timeout=30)
            with self.lock:
                self.sending -= 1
                if status == 202:
                    self.accepted.add(body["eventId"])
                else:
                    key = str(status or "no reply")
                    self.refused[key] = self.refused.get(key, 0) + 1

        def run():
            with ThreadPoolExecutor(16) as pool:
                list(pool.map(one, range(start, start + count)))
            with self.lock:
                accepted, refused = len(self.accepted), dict(self.refused)
            self.log(f"Done sending: {accepted} accepted (202) in total"
                     + (f"; refused so far: {refused}" if refused else ""))

        threading.Thread(target=run, daemon=True).start()

    def receiver(self, mode):
        status, _ = http("PUT", RECEIVER + "/control",
                         {"mode": "HEALTHY" if mode == "SLOW" else mode, "delayMs": RECEIVER_MODES[mode]})
        self.log(f"Receiver set to {mode}" + (" (1 s per message)" if mode == "SLOW" else "")
                 + ("" if status == 200 else f" FAILED (status {status})"))

    def service(self, name, action):
        verb = {"kill": "kill", "stop": "stop", "start": "start"}[action]
        self.log(f"docker compose {verb} {name} ...")
        result = compose(verb, name)
        self.log(f"{name}: {verb} " + ("done" if result.returncode == 0 else "FAILED: " + result.stderr.strip()[-200:]))

    def replay_dead(self):
        ids, cursor = [], None
        while True:
            url = API + "/v1/deliveries?status=DEAD&limit=100" + (f"&cursor={cursor}" if cursor else "")
            status, page = http("GET", url, headers=self.auth)
            if status != 200:
                self.log(f"Could not list DEAD deliveries (status {status})")
                return
            ids += [d["id"] for d in page["items"]]
            cursor = page.get("nextCursor")
            if not cursor:
                break
        ok = sum(1 for i in ids if http("POST", f"{API}/v1/deliveries/{i}/replay", headers=self.auth)[0] == 202)
        self.log(f"Replayed {ok} of {len(ids)} DEAD deliveries")

    # ------------------------------------------------------------ polling

    def poll_forever(self):
        services_at = 0
        services = {}
        while True:
            if time.time() - services_at > 2:
                services = container_states()
                services_at = time.time()
            s_status, summary = http("GET", API + "/v1/deliveries/summary", headers=self.auth, timeout=4)
            r_status, stats = http("GET", RECEIVER + "/stats", timeout=3)
            _, control = http("GET", RECEIVER + "/control", timeout=3)
            _, received = http("GET", RECEIVER + "/received-ids", timeout=3)
            l_status, recent = http("GET", API + "/v1/deliveries?limit=12", headers=self.auth, timeout=4)
            with self.lock:
                accepted = set(self.accepted)
                snap = {
                    "time": f"{datetime.now():%H:%M:%S}",
                    "api": s_status,
                    "summary": summary if s_status == 200 else self.snapshot.get("summary"),
                    "receiver": stats if r_status == 200 else None,
                    "control": control,
                    "services": services,
                    "accepted": len(accepted),
                    "refused": dict(self.refused),
                    "sending": self.sending,
                    "recent": recent["items"] if l_status == 200 else self.snapshot.get("recent", []),
                    "log": list(self.log_lines),
                }
            snap["missing"] = len(accepted - set(received)) if received is not None else None
            with self.lock:
                self.snapshot = snap
            time.sleep(1)


def container_states():
    """{service: 'running' | 'exited' | ...} from docker compose ps."""
    result = compose("ps", "-a", "--format", "json", timeout=20)
    states = {}
    for line in result.stdout.strip().splitlines():
        try:
            rows = json.loads(line)
        except json.JSONDecodeError:
            continue
        for row in rows if isinstance(rows, list) else [rows]:
            states[row.get("Service")] = (row.get("State") or "?") + (f" ({row['Health']})" if row.get("Health") else "")
    return {name: states.get(name, "not created") for name in SERVICES}


DEMO = None


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass  # keep the console for the action log

    def host_ok(self):
        if self.headers.get("Host") not in ALLOWED_HOSTS:
            self.reply(403, {"error": "wrong host"})
            return False
        return True

    def reply(self, status, payload, content_type="application/json"):
        data = payload.encode() if isinstance(payload, str) else json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if not self.host_ok():
            return
        if self.path == "/":
            self.reply(200, PAGE, "text/html; charset=utf-8")
        elif self.path == "/api/state":
            with DEMO.lock:
                self.reply(200, DEMO.snapshot)
        else:
            self.reply(404, {"error": "not found"})

    def do_POST(self):
        if not self.host_ok():
            return
        if self.headers.get("X-Dashboard") != "1":
            self.reply(403, {"error": "missing X-Dashboard header"})
            return
        length = min(int(self.headers.get("Content-Length") or 0), 10_000)
        try:
            body = json.loads(self.rfile.read(length) or b"{}")
        except json.JSONDecodeError:
            self.reply(400, {"error": "bad JSON"})
            return
        action = self.path.removeprefix("/api/")
        if action == "send":
            count = int(body.get("count", 100))
            if not 1 <= count <= 2000:
                self.reply(400, {"error": "count must be 1 to 2000"})
                return
            DEMO.send(count)
        elif action == "receiver" and body.get("mode") in RECEIVER_MODES:
            DEMO.receiver(body["mode"])
        elif action == "service" and body.get("name") in SERVICES and body.get("action") in ("kill", "stop", "start"):
            threading.Thread(target=DEMO.service, args=(body["name"], body["action"]), daemon=True).start()
        elif action == "replay":
            threading.Thread(target=DEMO.replay_dead, daemon=True).start()
        elif action == "reset":
            DEMO.new_sender()
        else:
            self.reply(400, {"error": "unknown action"})
            return
        self.reply(202, {"ok": True})


PAGE = r"""<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Dakiya live</title>
<style>
:root{--bg:#f6f7f9;--card:#fff;--ink:#1d2330;--muted:#677084;--line:#e3e6ec;--accent:#2f6fde;
--ok:#1f9d55;--warn:#c27c0e;--bad:#d64545;--chip:#eef1f6}
@media (prefers-color-scheme:dark){:root{--bg:#12151b;--card:#1b2029;--ink:#e7eaf0;--muted:#9aa3b5;--line:#2b3240;
--accent:#6b9cff;--ok:#3ccf7e;--warn:#e6a23c;--bad:#ff6b6b;--chip:#252c38}}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--ink);font:15px/1.45 system-ui,Segoe UI,sans-serif}
header{padding:18px 24px;display:flex;flex-wrap:wrap;gap:12px;align-items:baseline;justify-content:space-between}
h1{margin:0;font-size:22px}h1 small{color:var(--muted);font-weight:400;font-size:14px;margin-left:8px}
main{padding:0 24px 24px;display:grid;gap:16px;grid-template-columns:repeat(12,1fr)}
.card{background:var(--card);border:1px solid var(--line);border-radius:12px;padding:16px}
.span12{grid-column:span 12}.span8{grid-column:span 8}.span4{grid-column:span 4}.span6{grid-column:span 6}
@media (max-width:900px){.span8,.span4,.span6{grid-column:span 12}}
h2{margin:0 0 12px;font-size:13px;text-transform:uppercase;letter-spacing:.06em;color:var(--muted)}
.pipe{display:flex;align-items:stretch;gap:6px;flex-wrap:wrap}
.stage{flex:1;min-width:110px;border-radius:10px;padding:12px;background:var(--chip);text-align:center}
.stage b{display:block;font-size:30px;font-variant-numeric:tabular-nums}.stage span{color:var(--muted);font-size:13px}
.arrow{align-self:center;color:var(--muted)}
.stage.DELIVERED b{color:var(--ok)}.stage.DEAD b{color:var(--bad)}.stage.SENDING b{color:var(--accent)}
.proof{display:grid;grid-template-columns:repeat(3,1fr);gap:10px;text-align:center}
.proof b{display:block;font-size:30px;font-variant-numeric:tabular-nums}.proof span{color:var(--muted);font-size:13px}
.verdict{margin-top:12px;padding:10px;border-radius:8px;text-align:center;font-weight:600;background:var(--chip)}
.verdict.ok{color:var(--ok)}.verdict.wait{color:var(--warn)}
.row{display:flex;flex-wrap:wrap;gap:8px;align-items:center;margin-bottom:10px}.row label{min-width:92px;color:var(--muted)}
button{font:inherit;border:1px solid var(--line);background:var(--card);color:var(--ink);border-radius:8px;padding:7px 12px;cursor:pointer}
button:hover{border-color:var(--accent)}button.primary{background:var(--accent);border-color:var(--accent);color:#fff}
button.danger{color:var(--bad)}input{font:inherit;width:84px;padding:6px 8px;border-radius:8px;border:1px solid var(--line);background:var(--card);color:var(--ink)}
.pill{display:inline-block;padding:2px 9px;border-radius:99px;font-size:13px;background:var(--chip)}
.pill.up{color:var(--ok)}.pill.down{color:var(--bad)}
table{width:100%;border-collapse:collapse;font-size:13px}td,th{padding:6px 8px;border-bottom:1px solid var(--line);text-align:left}
th{color:var(--muted);font-weight:500}code{font-size:12px}
.log{font:12px/1.6 ui-monospace,Consolas,monospace;max-height:260px;overflow:auto;white-space:pre-wrap;color:var(--muted)}
.note{color:var(--muted);font-size:13px;margin:8px 0 0}
</style></head><body>
<header><h1>Dakiya<small>live dashboard &middot; real system on this laptop</small></h1>
<div id="status" class="note">connecting...</div></header>
<main>
<section class="card span12"><h2>Deliveries for this demo sender (from PostgreSQL, every second)</h2>
<div class="pipe" id="pipe"></div>
<p class="note">PENDING = saved, waiting for the publisher &middot; QUEUED = handed to Kafka, with a lease &middot;
SENDING = a worker is calling the receiver, with a lease &middot; DEAD = all attempts failed (replayable)</p></section>

<section class="card span4"><h2>Proof: nothing lost</h2>
<div class="proof"><div><b id="acc">0</b><span>accepted (202)</span></div>
<div><b id="rec">0</b><span>received, unique</span></div><div><b id="miss">0</b><span>not yet received</span></div></div>
<div class="proof" style="margin-top:10px"><div><b id="rep">0</b><span>repeats (same ID)</span></div>
<div><b id="ref">0</b><span>refused by API (not promised)</span></div><div><b id="inflight">0</b><span>requests in flight</span></div></div>
<div class="verdict" id="verdict">waiting</div></section>

<section class="card span8"><h2>Controls</h2>
<div class="row"><label>Sender</label><input id="count" type="number" value="300" min="1" max="2000">
<button class="primary" onclick="post('send',{count:+document.getElementById('count').value})">Send events</button>
<button onclick="post('replay')">Replay all DEAD</button><button onclick="post('reset')">New demo</button></div>
<div class="row"><label>Receiver</label><span class="pill" id="rmode">?</span>
<button onclick="post('receiver',{mode:'HEALTHY'})">Healthy</button><button onclick="post('receiver',{mode:'SLOW'})">Slow (1 s)</button>
<button class="danger" onclick="post('receiver',{mode:'DOWN'})">Down (503)</button><button class="danger" onclick="post('receiver',{mode:'LOSE_REPLY'})">Lose replies</button></div>
<div class="row"><label>Worker</label><span class="pill" id="s-app-worker">?</span>
<button class="danger" onclick="post('service',{name:'app-worker',action:'kill'})">Kill</button>
<button onclick="post('service',{name:'app-worker',action:'start'})">Start</button></div>
<div class="row"><label>Kafka</label><span class="pill" id="s-kafka">?</span>
<button class="danger" onclick="post('service',{name:'kafka',action:'stop'})">Stop</button>
<button onclick="post('service',{name:'kafka',action:'start'})">Start</button></div>
<div class="row"><label>PostgreSQL</label><span class="pill" id="s-postgres">?</span>
<button class="danger" onclick="post('service',{name:'postgres',action:'stop'})">Stop</button>
<button onclick="post('service',{name:'postgres',action:'start'})">Start</button></div>
<p class="note">Try: set the receiver to Slow, send 300, kill the worker while SENDING &gt; 0, start it again,
and watch "not yet received" return to 0. With the fast profile a lease ends after 15 s.</p></section>

<section class="card span8"><h2>Latest deliveries</h2>
<table><thead><tr><th>Delivery</th><th>Status</th><th>Attempts</th><th>Last error</th><th>Created</th></tr></thead>
<tbody id="recent"></tbody></table></section>
<section class="card span4"><h2>What happened</h2><div class="log" id="log"></div></section>
</main>
<script>
const STAGES=["PENDING","QUEUED","SENDING","DELIVERED","DEAD"];
function el(id){return document.getElementById(id)}
function esc(v){return String(v??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]))}
function text(id,v){el(id).textContent=v}
async function post(action,body){
  await fetch('/api/'+action,{method:'POST',headers:{'Content-Type':'application/json','X-Dashboard':'1'},body:JSON.stringify(body||{})});
  refresh();
}
function pill(id,state){const p=el(id);p.textContent=state||'?';p.className='pill '+(/running|healthy|HEALTHY|SLOW/.test(state||'')?'up':'down')}
async function refresh(){
  let s;try{s=await (await fetch('/api/state')).json()}catch(e){text('status','dashboard not reachable');return}
  if(!s.time)return;
  text('status',(s.api===200?'API OK':'API answered '+(s.api||'nothing')+' (is PostgreSQL down?)')+' · updated '+s.time);
  const sum=s.summary||{};
  el('pipe').innerHTML=STAGES.map((k,i)=>(i?'<span class="arrow">'+(i===4?'/':'→')+'</span>':'')+
    '<div class="stage '+k+'"><b>'+(sum[k]??'-')+'</b><span>'+k+'</span></div>').join('');
  const r=s.receiver||{};
  text('acc',s.accepted);text('rec',r.uniqueIds??'-');text('miss',s.missing??'-');text('rep',r.repeats??'-');
  text('ref',Object.values(s.refused||{}).reduce((a,b)=>a+b,0));text('inflight',s.sending);
  const busy=(sum.PENDING||0)+(sum.QUEUED||0)+(sum.SENDING||0)+s.sending;
  const v=el('verdict');
  if(s.accepted===0){v.className='verdict';v.textContent='Send some events to start'}
  else if(busy===0&&s.missing===0){v.className='verdict ok';v.textContent='Settled: every accepted event was received. Missing = 0'+(sum.DEAD?' ('+sum.DEAD+' DEAD, replayable)':'')}
  else {v.className='verdict wait';v.textContent='Still working: '+busy+' not finished yet'}
  const c=s.control||{};pill('rmode',c.mode?(c.mode==='HEALTHY'&&c.delayMs>0?'SLOW '+c.delayMs+' ms':c.mode):'unreachable');
  for(const [k,v2] of Object.entries(s.services||{}))pill('s-'+k,v2);
  el('recent').innerHTML=(s.recent||[]).map(d=>'<tr><td><code>'+esc(d.id.slice(0,8))+'</code></td><td>'+esc(d.status)+'</td><td>'+
    esc(d.attemptCount)+' / '+esc(d.maxAttempts)+'</td><td>'+esc(d.lastError)+'</td><td>'+esc((d.createdAt||'').slice(11,19))+'</td></tr>').join('');
  el('log').textContent=(s.log||[]).join('\n');
}
setInterval(refresh,1000);refresh();
</script></body></html>"""


def main():
    global DEMO
    try:
        DEMO = Demo()
    except RuntimeError as e:
        sys.exit(str(e))
    threading.Thread(target=DEMO.poll_forever, daemon=True).start()
    server = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    print(f"Dakiya dashboard on http://127.0.0.1:{PORT}  (Ctrl+C to stop)", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
