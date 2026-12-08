# Phase 7: Signatures and URL safety

## What we built, in five simple sentences
1. Every message carries a signature: an HMAC of its ID, its timestamp and its exact body, made with a secret only Dakiya and FoodApp know.
2. FoodApp recomputes it, compares in constant time, and refuses old timestamps, so fakes and replays of captured messages fail.
3. Dakiya refuses to register URLs that point at private places: localhost, 10.x, 192.168.x, 169.254.169.254 (cloud credentials) and others.
4. It checks AGAIN every time it connects, using the exact addresses it checked, so changing DNS later (rebinding) does not help an attacker.
5. receiver-sim now verifies signatures like a real receiver, and counts what it rejects.

## New words
| Word | Simple meaning | Where in our code |
|------|----------------|-------------------|
| Hash (SHA-256) | A fingerprint of data; anyone can compute it, nobody can reverse it | API keys (`ApiKeyService`) |
| Encryption (AES-GCM) | Locking data so only the key holder can read it back | endpoint secrets (`SecretCipher`) |
| HMAC | A fingerprint that needs a secret key; proves who made it and that nothing changed | `SignatureService` |
| Constant-time compare | Takes the same time whether 1 or 40 characters match, so timing reveals nothing | `MessageDigest.isEqual` |
| Replay attack | Sending a captured, genuine message again later | stopped by the signed timestamp |
| SSRF | Tricking a server into calling places only it can reach | `UrlGuard` |
| DNS rebinding | A name that resolves to a safe address at check time and a private one later | `SafeDnsResolver` |
| Link-local 169.254.169.254 | Where cloud machines hand out their credentials | refused by `UrlGuard` |

## Follow one signed message
1. The worker claims the delivery; the claim returns `now()` from the database: `claimedAt`.
2. It decrypts the endpoint secret (`SecretCipher`) and computes
   `v1,` + base64(HMAC-SHA256(key, eventId + "." + claimedAt seconds + "." + body)).
3. Headers: `webhook-id` = event ID (same on every retry), `webhook-timestamp`, `webhook-signature`.
   The body sent is the exact stored text that was signed.
4. Apache HttpClient asks `SafeDnsResolver` for the host's addresses. Any unsafe address:
   `UrlBlockedException`, the attempt fails with `URL_BLOCKED`, no connection is made.
5. FoodApp (receiver-sim) recomputes the signature and checks the timestamp; wrong = 401.

## The most important code
```java
// SafeDnsResolver: the connection uses exactly the addresses we checked
public InetAddress[] resolve(String host) throws UnknownHostException {
    String bare = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
    InetAddress[] addresses = resolver.resolve(bare);
    if (guard.isAllowedHost(bare)) {
        return addresses;                         // development exceptions only
    }
    for (InetAddress address : addresses) {
        if (UrlGuard.isUnsafe(address)) {
            throw new UrlBlockedException("Refusing to connect to an unsafe address");
        }
    }
    return addresses;
}
```
- Checking only at registration is not enough: the attacker registers `evil.example` pointing to
  a public IP, then changes it to 169.254.169.254.
- Checking with a separate DNS lookup before connecting is not enough either: the second lookup,
  made by the HTTP client, could return a different answer. So the check sits INSIDE the client's
  own lookup.
- IP addresses typed into the URL skip DNS, so `WebhookSender` checks them before connecting.
- Redirects are off: a public receiver could otherwise answer "302 -> http://localhost/".

## What can go wrong
| Problem | What happens |
|---------|--------------|
| Someone registers `http://169.254.169.254/` | 400 |
| DNS changes to 127.0.0.1 after registration | every attempt fails with `URL_BLOCKED`, ends DEAD |
| A body is changed on the way | the signature no longer matches; FoodApp replies 401 |
| A captured message is sent again an hour later | timestamp too old; FoodApp replies 401 |
| The secret leaks | rotate it (a receiver can accept several signatures at once) |
| Development needs `http://receiver-sim` | `allow-http` and `allowed-hosts` are set by Compose and tests only; empty in `application.yml` |

## Try it yourself
1. Get your endpoint's secret (shown once at registration) and give it to receiver-sim:
   `curl -X PUT 127.0.0.1:9090/control -H "Content-Type: application/json" -d '{"secret":"whsec_..."}'`
2. Send events: `curl 127.0.0.1:9090/stats` shows them accepted, `rejected: 0`.
3. Post to receiver-sim yourself with a changed body and an old signature: 401, `rejected` grows.
4. Register `http://169.254.169.254/` as an endpoint: 400.

## Interview questions
1. Hashing, encryption and HMAC? — Hash: one-way fingerprint, no key (we store API keys this way). Encryption: two-way with a key (endpoint secrets, because we need them back to sign). HMAC: a keyed fingerprint that proves the sender knew the key and nothing changed.
2. What is SSRF? Give an example. — Making our server send requests for the attacker: registering `http://169.254.169.254/latest/meta-data/` as a webhook URL so Dakiya fetches cloud credentials.
3. Why include a timestamp in the signature? — So an attacker cannot change it, and the receiver can refuse old messages: a captured message cannot be replayed later.
4. Why compare signatures in constant time? — A normal comparison stops at the first wrong character; measuring the time would let an attacker guess the signature one character at a time.
5. Why is `webhook-id` the event ID and not the delivery ID? — The receiver deduplicates by it; one business event must look the same on every retry and replay.
