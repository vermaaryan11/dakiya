# API

Base URL when running locally: `http://localhost:8080`

| Method and path | Login | Success |
|-----------------|-------|---------|
| POST /admin/applications | admin token | 201 |
| POST /v1/endpoints | API key | 201 |
| GET /v1/endpoints | API key | 200 |
| GET /v1/endpoints/{id} | API key | 200 |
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
- `url`: http or https, at most 2048 characters, must have a host, no `user:password@`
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
Errors: 400 (bad url or eventTypes), 401.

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
