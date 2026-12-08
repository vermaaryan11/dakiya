// k6 load test for POST /v1/events.
//
// Sends a CONSTANT number of requests per second (RATE), whatever the server's speed,
// so a slow server shows up as slow replies instead of as fewer requests.
//
// Variables:  BASE_URL  e.g. http://app-api:8080 (inside the Compose network)
//             API_KEY   a sender's key (dak_...)
//             RATE      requests per second (default 50)
//             DURATION  default 60s
//             RUN_ID    makes Idempotency-Keys unique per run (default: start time)
//             OUT       where to write the JSON summary (default /out/summary.json)
import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';

const RATE = parseInt(__ENV.RATE || '50', 10);
const RUN_ID = __ENV.RUN_ID || `${Date.now()}`;

export const options = {
  scenarios: {
    events: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: __ENV.DURATION || '60s',
      preAllocatedVUs: Math.max(50, RATE * 2),
      maxVUs: Math.max(400, RATE * 25),
    },
  },
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
};

export default function () {
  const n = exec.scenario.iterationInTest;
  const res = http.post(
    `${__ENV.BASE_URL}/v1/events`,
    JSON.stringify({ type: 'payment.success', data: { orderId: n, amount: 500 } }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${__ENV.API_KEY}`,
        'Idempotency-Key': `load-${RUN_ID}-${n}`,
      },
      timeout: '30s',
    },
  );
  check(res, { 'status is 202': (r) => r.status === 202 });
}

export function handleSummary(data) {
  const m = data.metrics;
  const v = (name, stat) => (m[name] && m[name].values[stat] !== undefined ? m[name].values[stat] : null);
  const line = {
    rate: RATE,
    requests: v('http_reqs', 'count'),
    p50_ms: v('http_req_duration', 'med'),
    p95_ms: v('http_req_duration', 'p(95)'),
    p99_ms: v('http_req_duration', 'p(99)'),
    error_rate: 1 - (v('checks', 'rate') ?? 0),
    dropped_iterations: v('dropped_iterations', 'count') ?? 0,
  };
  return {
    stdout: `RESULT ${JSON.stringify(line)}\n`,
    [__ENV.OUT || '/out/summary.json']: JSON.stringify(data, null, 2),
  };
}
