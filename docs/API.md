# API

Base URL when running locally: `http://localhost:8080`

| Method and path | Login | Success |
|-----------------|-------|---------|
| POST /admin/applications | admin token | 201 |
| POST /v1/endpoints | API key | 201 |
| GET /v1/endpoints | API key | 200 |
| GET /v1/endpoints/{id} | API key | 200 |
| POST /v1/events | API key | 202 |
| GET /v1/deliveries | API key | 200 |
| GET /v1/deliveries/summary | API key | 200 |
| GET /v1/deliveries/{id} | API key | 200 |
| POST /v1/deliveries/{id}/replay | API key | 202 |
| GET /actuator/health | none | 200 |

Headers:
- Admin token: `X-Admin-Token: <token>` (the value of `DAKIYA_ADMIN_TOKEN` in `.env`)
- API key: `Authorization: Bearer <api key>`

## Errors
Every error uses Spring's ProblemDetail JSON (RFC 9457). `type` is left out when it is
`about:blank`, the standard default.
```json
{ "title": "Unauthorized", "status": 401, "detail": "Missing or invalid credentials" }
```
| Status | When |
|--------|------|
| 400 | Invalid input (validation) |
| 401 | Missing or wrong API key / admin token |
| 404 | Not found, OR it belongs to another sender (we never reveal which) |
| 409 | Same Idempotency-Key with a different body; or replay of a delivery that is not DEAD |
| 413 | Body larger than 256 KB |
| 503 | The database is unavailable; retry later |

Shell variables used in the examples (Git Bash):
```bash
ADMIN=$(grep DAKIYA_ADMIN_TOKEN .env | cut -d= -f2)
```

## POST /admin/applications
Purpose: register a sender (such as PayApp) and receive its API key. The key is shown ONCE;
Dakiya stores only its SHA-256 hash.

Headers: `X-Admin-Token`, `Content-Type: application/json`

Request:
```json
{ "name": "PayApp" }
```
Reply 201:
```json
{ "id": "714a22c1-...", "name": "PayApp", "apiKey": "dak_Qm9i..." }
```
Errors: 400 (name missing or longer than 100), 401 (wrong admin token).

```bash
curl -s -X POST localhost:8080/admin/applications \
  -H "X-Admin-Token: $ADMIN" -H "Content-Type: application/json" \
  -d '{"name":"PayApp"}'
KEY=dak_...   # copy the apiKey from the reply
```

## POST /v1/endpoints
Purpose: register a receiver URL and the event types it wants. Returns the signing secret
ONCE; Dakiya stores it encrypted (AES-256-GCM).

Rules:
- `url`: https (plain http only in development), at most 2048 characters, must have a host,
  no `user:password@`, and the host must not be or resolve to a private, loopback, link-local
  (169.254.169.254), "any", multicast, carrier-NAT or IPv6-local address (SSRF protection,
  Decision 17). The same check runs again every time Dakiya connects.
- `eventTypes`: 1 to 20 values, each matching `[a-z0-9_]+(\.[a-z0-9_]+)*` (e.g. `payment.success`)

Request:
```json
{ "url": "http://receiver-sim:9090/hook", "eventTypes": ["payment.success"] }
```
Reply 201:
```json
{ "id": "721c1404-...", "url": "http://receiver-sim:9090/hook",
  "eventTypes": ["payment.success"], "secret": "whsec_k2Jv..." }
```
Errors: 400 (bad or unsafe url, bad eventTypes), 401.

```bash
curl -s -X POST localhost:8080/v1/endpoints \
  -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" \
  -d '{"url":"http://receiver-sim:9090/hook","eventTypes":["payment.success"]}'
```

## GET /v1/endpoints
Purpose: list this sender's endpoints. The secret is never returned.
```bash
curl -s localhost:8080/v1/endpoints -H "Authorization: Bearer $KEY"
```
Reply 200:
```json
[ { "id": "721c1404-...", "url": "http://receiver-sim:9090/hook",
    "eventTypes": ["payment.success"], "createdAt": "2026-12-08T06:38:09.698Z" } ]
```

## GET /v1/endpoints/{id}
Purpose: one endpoint. Another sender's endpoint gives 404 (not 403).
```bash
curl -s localhost:8080/v1/endpoints/721c1404-... -H "Authorization: Bearer $KEY"
```
Errors: 400 (not a UUID), 401, 404.

## GET /actuator/health
Open to everyone. Reply 200: `{"status":"UP", ...}`

## POST /v1/events
Purpose: give Dakiya a message. Dakiya saves the event AND one delivery per subscribed
endpoint in one transaction (R1), then replies 202 at once. It does NOT wait for the receiver.

Headers: `Authorization`, `Content-Type: application/json`,
`Idempotency-Key: <1 to 200 characters>` (required).

Rules:
- `type`: matches `[a-z0-9_]+(\.[a-z0-9_]+)*`, at most 100 characters
- `data`: a JSON object
- whole body at most 256 KB (413 otherwise)
- the same Idempotency-Key with the same body gives back the first event (`duplicate: true`);
  with a different body it gives 409

Request:
```json
{ "type": "payment.success", "data": { "orderId": "A-17", "amount": 499 } }
```
Reply 202:
```json
{ "eventId": "0f1c8e2a-...", "duplicate": false, "deliveries": 1 }
```
```bash
curl -s -X POST localhost:8080/v1/events \
  -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" \
  -H "Idempotency-Key: order-A-17-paid" \
  -d '{"type":"payment.success","data":{"orderId":"A-17","amount":499}}'
```

What the receiver gets (body is the exact stored text):
```json
{ "id": "0f1c8e2a-...", "type": "payment.success", "timestamp": "2026-12-08T10:00:00.123Z",
  "data": { "orderId": "A-17", "amount": 499 } }
```
with headers `webhook-id`, `webhook-timestamp`, `webhook-signature` (see below).

## GET /v1/deliveries
Purpose: list this sender's deliveries, newest first.

Query parameters: `status` (optional: PENDING, QUEUED, SENDING, DELIVERED, DEAD),
`limit` (1 to 100, default 50), `cursor` (the `nextCursor` of the previous page).
```bash
curl -s "localhost:8080/v1/deliveries?status=DEAD&limit=50" -H "Authorization: Bearer $KEY"
```
Reply 200:
```json
{ "items": [ { "id": "6a3b...", "eventId": "0f1c...", "endpointId": "721c...",
               "status": "DEAD", "attemptCount": 6, "maxAttempts": 6,
               "nextAttemptAt": "...", "lastError": "HTTP_503",
               "createdAt": "...", "updatedAt": "...", "deliveredAt": null } ],
  "nextCursor": "MjAyNi0xMi0wOFQx..." }
```
`nextCursor` is null on the last page. Errors: 400 (bad status, limit or cursor), 401.

## GET /v1/deliveries/summary
Purpose: how many of this sender's deliveries are in each status.
```json
{ "PENDING": 0, "QUEUED": 0, "SENDING": 2, "DELIVERED": 98, "DEAD": 0 }
```

## GET /v1/deliveries/{id}
Purpose: one delivery with every attempt, oldest first.
```json
{ "id": "6a3b...", "status": "DELIVERED", "attemptCount": 3, "maxAttempts": 6, "...": "...",
  "attempts": [
    { "attemptNo": 1, "startedAt": "...", "durationMs": 12, "httpStatus": 503, "error": "HTTP_503" },
    { "attemptNo": 2, "startedAt": "...", "durationMs": 5003, "httpStatus": null, "error": "TIMEOUT" },
    { "attemptNo": 3, "startedAt": "...", "durationMs": 9, "httpStatus": 200, "error": null } ] }
```
Errors: 400 (not a UUID), 401, 404 (unknown, or another sender's).

## POST /v1/deliveries/{id}/replay
Purpose: try a DEAD delivery again (a new cycle of 6 attempts) after the receiver is fixed.
`attempt_count` is NOT reset (R5): attempt numbers continue from 7.
```bash
curl -s -X POST localhost:8080/v1/deliveries/6a3b.../replay -H "Authorization: Bearer $KEY"
```
Reply 202: `{ "id": "6a3b...", "status": "PENDING" }`

Errors: 401, 404 (unknown, or another sender's), 409 (not DEAD; two replays at the same
moment: only one gets 202).

## How a receiver verifies a message
Dakiya follows the Standard Webhooks specification. Every request carries:

| Header | Value |
|--------|-------|
| `webhook-id` | The event ID. The SAME on every retry and replay: use it to ignore repeats |
| `webhook-timestamp` | Unix seconds when this attempt started |
| `webhook-signature` | `v1,` + base64( HMAC-SHA256( key, id + "." + timestamp + "." + body ) ) |

`key` is the base64-decoded part of the endpoint secret after `whsec_`. `body` is the raw
request body, exactly as received: verify BEFORE parsing the JSON.

The receiver must:
1. recompute the signature and compare it in constant time;
2. refuse a timestamp more than 5 minutes old or in the future (stops replays of captured messages);
3. reply 2xx quickly, and ignore a `webhook-id` it has already processed.

Java (the same code as receiver-sim's `SignatureVerifier`):
```java
static boolean verify(String secret, String id, String timestamp, String signatureHeader,
                      String rawBody, long nowSeconds) throws Exception {
    long ts = Long.parseLong(timestamp);
    if (Math.abs(nowSeconds - ts) > 300) return false;
    byte[] key = Base64.getDecoder().decode(secret.substring("whsec_".length()));
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(key, "HmacSHA256"));
    String expected = "v1," + Base64.getEncoder().encodeToString(
            mac.doFinal((id + "." + ts + "." + rawBody).getBytes(StandardCharsets.UTF_8)));
    boolean ok = false;
    for (String candidate : signatureHeader.split(" ")) {     // several during secret rotation
        ok |= MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                                    candidate.getBytes(StandardCharsets.US_ASCII));
    }
    return ok;
}
```

Python (standard library only):
```python
import base64, hashlib, hmac, time

def verify(secret, msg_id, timestamp, signature_header, raw_body: bytes) -> bool:
    if abs(time.time() - int(timestamp)) > 300:
        return False
    key = base64.b64decode(secret.removeprefix("whsec_"))
    signed = f"{msg_id}.{timestamp}.".encode() + raw_body
    expected = "v1," + base64.b64encode(hmac.new(key, signed, hashlib.sha256).digest()).decode()
    return any(hmac.compare_digest(expected, s) for s in signature_header.split(" "))
```

## receiver-sim (test receiver, port 9090)
Plays FoodApp in demos and failure tests. Not part of Dakiya.

| Method and path | Purpose |
|-----------------|---------|
| POST /hook | Receives a webhook (needs `webhook-id`) |
| PUT /control | `{"mode":"HEALTHY|DOWN|LOSE_REPLY","delayMs":0,"secret":"whsec_..."}`; any field may be left out; `"secret":""` turns signature checks off |
| GET /control | `{"mode","delayMs","verifySignatures"}` (the secret is never shown) |
| GET /stats | `{"totalHits","uniqueIds","repeats","rejected"}` |
| GET /received-ids | Every accepted `webhook-id` |
| GET /hits | `{ "<webhook-id>": times accepted }` |
| POST /reset | Clears everything, back to HEALTHY with no secret |
