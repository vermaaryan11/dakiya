# Phase 2: Applications, API keys and endpoints

## What we built, in five simple sentences
1. An admin can create a sender (an "application" such as PayApp) and gets back an API key once.
2. Dakiya stores only a SHA-256 hash of that key, so a stolen database cannot be used to log in.
3. A sender can register receiver URLs ("endpoints") and say which event types each one wants.
4. Each endpoint gets a signing secret, which Dakiya stores ENCRYPTED with AES-256-GCM.
5. One sender can never see another sender's endpoints: the answer is always 404.

## New words
| Word | Simple meaning | Where in our code |
|------|----------------|-------------------|
| Authentication | Proving WHO you are (the API key) | `ApiKeyAuthenticationFilter` |
| Authorization | Deciding WHAT you may do (`/v1/**` needs role APP) | `SecurityConfig` |
| Hash | A one-way fingerprint; you cannot get the input back | `ApiKeyService.hash` |
| Encryption | Two-way scrambling; the key turns it back into the original | `SecretCipher` |
| AES-GCM | Encryption that also detects any change to the stored data | `SecretCipher` |
| Nonce | A random "number used once" so equal texts encrypt differently | `SecretCipher.encrypt` |
| Constant-time comparison | Comparing secrets in a way that takes the same time whether they match early or late | `AdminTokenFilter` |
| Stateless | The server remembers no session; each request carries its own key | `SecurityConfig` |
| Flyway migration | A numbered SQL file that creates or changes tables, run once | `V1__applications_and_endpoints.sql` |

## Follow one request
`GET /v1/endpoints/{id}` with `Authorization: Bearer dak_...`
1. `ApiKeyAuthenticationFilter.doFilterInternal` reads the header and calls `ApiKeyService.hash`.
2. `ApplicationRepository.findByApiKeyHash` finds PayApp; the filter stores `AppPrincipal(PayApp's id)`.
3. `SecurityConfig` checks `/v1/**` needs role APP: allowed.
4. `EndpointController.get` calls `EndpointService.get(CurrentApp.id(), id)`.
5. `EndpointRepository.findByIdAndApplicationId` only finds it if it belongs to PayApp; otherwise `NotFoundException`, and `ApiExceptionHandler` replies 404.

## The most important code
```java
String header = request.getHeader("Authorization");          // 1
if (header != null && header.startsWith(BEARER)) {            // 2
    String apiKey = header.substring(BEARER.length()).strip(); // 3
    applications.findByApiKeyHash(apiKeyService.hash(apiKey))  // 4
        .ifPresent(app -> {                                    // 5
            var auth = UsernamePasswordAuthenticationToken.authenticated(
                new AppPrincipal(app.getId()), null,           // 6
                List.of(new SimpleGrantedAuthority("ROLE_APP")));
            SecurityContextHolder.getContext().setAuthentication(auth); // 7
        });
}
chain.doFilter(request, response);                             // 8
```
1-3. Read the key from the header. 4. Hash it and look up the hash (we never stored the key).
5. Only if found... 6. ...make a "logged in" object holding the application ID and role APP.
7. Remember it for this request only. 8. Continue; if nobody logged in, Security answers 401.

## What can go wrong
| Problem | What Dakiya does |
|---------|------------------|
| Database is stolen | Attacker gets key hashes (useless) and encrypted secrets (useless without the master key) |
| Someone guesses another sender's endpoint ID | 404, so they cannot even tell it exists |
| The master key is lost | Stored secrets cannot be decrypted; endpoints must be re-registered. Back it up safely |
| Someone changes an encrypted secret in the DB | GCM decryption fails instead of returning wrong data |
| The filter is registered twice | Avoided: the filters are not Spring beans |

## Try it yourself
1. Create PayApp with curl (see docs/API.md), then call `GET /v1/endpoints` with and without the key.
2. Create a second application and try to read PayApp's endpoint with its key. You get 404.
3. In psql: `SELECT api_key_hash FROM applications;` and check that your key is not there.

## Interview questions
1. Why hash the API key but encrypt the endpoint secret? — We only need to CHECK the key (compare hashes), but we must USE the secret later to sign messages, so we need it back.
2. Why is SHA-256 fine for API keys but not passwords? — Keys are 256 random bits, impossible to guess; passwords are human and guessable, so they need slow hashes like bcrypt.
3. Authentication vs authorization? — Authentication: who are you (API key). Authorization: what may you do (APP may call /v1, ADMIN may call /admin).
4. Why 404 and not 403 for another customer's endpoint? — 403 confirms the ID exists; 404 reveals nothing.
5. Why constant-time comparison for the admin token? — A normal comparison returns faster when the first characters are wrong, which leaks the token bit by bit through timing.
