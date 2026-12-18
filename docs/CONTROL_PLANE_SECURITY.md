# Phase 3 — Control Plane security

**Phase 3 implemented and verified locally.** This guide records the Phase 3 management surface. See [Phase 4 permissions](API_KEYS_AND_POLICIES.md#management-api) for additional JWT-protected routes and the boundary between ADMIN rights and key ownership. Read the [blueprint](ENGINEERING_BLUEPRINT.md) for future gateway traffic and the [decision records](ARCHITECTURE_DECISIONS.md) for architectural context. All examples use fictitious values. Use HTTPS outside local development.

## Setup and operation

Use Java 21 and the [local startup instructions](../README.md#local-development). Compose only starts PostgreSQL and Redis. The JVM receives exported variables separately. Keep the private `.env` outside version control with permissions 600. Do not print it, run with shell tracing, paste a live token into a URL or share login responses.

| Setting | Meaning |
| --- | --- |
| `JWT_SECRET` | Required standard Base64 encoding of at least 32 cryptographically random bytes. Share the same key only among trusted replicas of this deployment. |
| `JWT_ISSUER` | Explicit token issuer, default `ratelimitx`. Configure a distinct issuer and key per environment. |
| `JWT_LIFETIME` | Spring duration, default `30m`. Choose whole seconds between 1 second and 24 hours. The login response reports seconds. |
| `ADMIN_BOOTSTRAP_ENABLED` | Default false. Only true enables startup provisioning. |
| `ADMIN_NAME`, `ADMIN_EMAIL`, `ADMIN_PASSWORD` | Required only while provisioning. The same field rules apply as for registration. |

On a new machine, first set the database password in a private editor. For an existing Phase 2 file, retain its database settings. Add the missing settings from [.env.example](../.env.example). This one-time command fills a blank or absent JWT key without displaying it. Run in the repository root with the app stopped.

```sh
python3 - <<'PY'
from pathlib import Path
from base64 import b64encode
from secrets import token_bytes

path = Path(".env")
path.chmod(0o600)
lines = path.read_text().splitlines()
if any(line.startswith("JWT_SECRET=") and line != "JWT_SECRET=" for line in lines):
    raise SystemExit("Existing signing key preserved")
lines = [line for line in lines if line != "JWT_SECRET="]
lines.append("JWT_SECRET=" + b64encode(token_bytes(32)).decode())
path.write_text("\n".join(lines) + "\n")
PY
```

Restart the JVM after changes. Never share the local key with CI. Tests generate separate key material and use dynamically mapped PostgreSQL and Redis ports.

### Create the first administrator

1. Before public access, set `ADMIN_BOOTSTRAP_ENABLED=true` in the private file. Supply the three admin fields using a private editor. Use a unique, strong password kept in a password manager. Quote shell values containing spaces. Use only a trusted shell-compatible file.
2. Start one instance. Before accepting traffic, the enabled bootstrap validates all fields and calls the transactional role-specific creation path. The new account receives ADMIN and FREE.
3. A matching ADMIN email causes no update, including when the provided password differs. A matching USER causes startup failure. Investigate the collision and choose an unused administrator address. No API promotes the account.
4. Stop the JVM. Set the flag to false, remove the three admin values from the file and clear any exported copies. Restart in a fresh shell. Check login and the admin list. Repeating provisioning with a **different** email can create another administrator, so keep the switch off.

Bootstrap needs deployment access. It avoids a public privileged signup path and hand-written password hashes. Environment variables can still be read by privileged processes, so use managed secret injection in deployed environments.

## HTTP reference

Paths are relative to `http://127.0.0.1:8080`. JSON bodies require `Content-Type: application/json`. Clients should keep bearer credentials private. Responses below omit transport headers.

### Register

```http
POST /api/v1/auth/register HTTP/1.1
Content-Type: application/json

{"name":"Ada","email":" Ada@Example.org ","password":"<private-password>"}

HTTP/1.1 201 Created
Content-Type: application/json

{"id":42,"name":"Ada","email":"ada@example.org","role":"USER","plan":"FREE","createdAt":"2026-12-16T10:00:00Z"}
```

The name is stripped, nonblank, limited to 100 characters and rejects control characters. Email is stripped and lowercased with Locale.ROOT before validation, limited to 254 characters. Passwords are never trimmed. Require a nonblank password with at least eight Unicode code points and at most 72 UTF-8 bytes. Unknown fields, including role, plan and ID, produce 400. A duplicate normalized email produces 409. This intentionally reveals registration conflicts, while login keeps account existence private.

```mermaid
flowchart TD
    R["Registration JSON"] --> V{"Valid normalized fields?"}
    V -->|No| B["400"]
    V -->|Yes| H["BCrypt with fresh salt"]
    H --> I["Insert USER with FREE in one transaction"]
    I --> U{"Unique email inserted?"}
    U -->|No| C["409 conflict"]
    U -->|Yes| S["Commit and return safe profile with 201"]
```

### Log in

```http
POST /api/v1/auth/login HTTP/1.1
Content-Type: application/json

{"email":"ada@example.org","password":"<private-password>"}

HTTP/1.1 200 OK
Content-Type: application/json

{"accessToken":"<signed-access-token>","tokenType":"Bearer","expiresIn":1800}
```

```mermaid
flowchart TD
    L["POST login"] --> M["AuthenticationManager"]
    M --> D["DaoAuthenticationProvider"]
    D --> U["UserDetailsService loads by normalized email"]
    U --> B{"Account and BCrypt match?"}
    B -->|No| E["Generic 401"]
    B -->|Yes| P["Authenticated ID and role"]
    P --> J["NimbusJwtEncoder signs HS256"]
    J --> T["200 accessToken, tokenType, expiresIn"]
```

### Read your profile

```http
GET /api/v1/users/me HTTP/1.1
Authorization: Bearer <signed-access-token>

HTTP/1.1 200 OK
Content-Type: application/json

{"id":42,"name":"Ada","email":"ada@example.org","role":"USER","plan":"FREE","createdAt":"2026-12-16T10:00:00Z"}
```

The principal name comes from the signed subject. An ID query parameter cannot change the identity. The service loads current profile data from PostgreSQL.

```mermaid
flowchart TD
    A["Protected MVC request"] --> F["BearerTokenAuthenticationFilter"]
    F --> D{"Present and valid HS256 token?"}
    D -->|No| E["401 problem"]
    D -->|Yes| C["Check issuer, timestamps, positive ID and role"]
    C --> V{"Claims valid?"}
    V -->|No| E
    V -->|Yes| S["SecurityContext for this request"]
    S --> Z["Authorize by HTTP method and path"]
```

### List users as an administrator

```http
GET /api/v1/admin/users?page=0&size=1 HTTP/1.1
Authorization: Bearer <admin-access-token>

HTTP/1.1 200 OK
Content-Type: application/json

{"users":[{"id":42,"name":"Ada","email":"ada@example.org","role":"USER","plan":"FREE","createdAt":"2026-12-16T10:00:00Z"}],"page":0,"size":1,"totalElements":2}
```

Pages are zero-based, default size 20, allowed size 1–100. Results use ascending ID. Invalid bounds or offsets exceeding the supported integer range produce 400. A JPA entity graph fetches the to-one plan with each page, avoiding a plan lookup per row. Pagination may require a count query. Large offsets can be slower than keyset pagination.

```mermaid
flowchart TD
    T{"Bearer credentials supplied?"} -->|No| P["Method and path"]
    T -->|Yes| V{"Valid token?"}
    V -->|No| N["401"]
    V -->|Yes| P
    P --> O{"POST register or login, or GET health?"}
    O -->|Yes| A["Public"]
    O -->|No| J{"Authenticated?"}
    J -->|No| N
    J -->|Yes| M{"GET users/me?"}
    M -->|Yes| U["Current profile"]
    M -->|No| R{"GET admin/users and ROLE_ADMIN?"}
    R -->|Yes| L["Paginated users"]
    R -->|No| X["403 default deny"]
```

The diagram shows the Phase 3 allowlist. Phase 4 extends it with the methods in the [management API](API_KEYS_AND_POLICIES.md#management-api). Only the exact approved health GET is public among Actuator endpoints. Info remains in the Actuator inventory but access is denied. Sending invalid bearer credentials can fail before route authorization, even on a public path.

### Errors

Controller advice and Spring Security handlers share Spring ProblemDetail. Both login failures and filter-level authentication failures send a Bearer challenge. A typical filter response is shown below. MVC can also provide an instance URI. No rejected values, stack traces or SQL details belong in responses.

```http
HTTP/1.1 401 Unauthorized
Content-Type: application/problem+json
WWW-Authenticate: Bearer

{"title":"Unauthorized","status":401,"detail":"Authentication failed."}
```

| Status | Caller action |
| --- | --- |
| 400 | Correct invalid JSON, fields or pagination. |
| 401 | Supply valid login credentials or obtain a fresh bearer token. |
| 403 | The authenticated role lacks permission. A new token for the same role cannot grant access. |
| 409 | The normalized email is already registered. |
| 500 | Unexpected failure. Investigate server-side without returning implementation details. |

## Current schema

V1 remains unchanged. V2 creates plans and seeds FREE 1/10, PRO 10/50 and ENTERPRISE 100/200, where the first number means sustained tokens per second and the second means burst capacity. No quota is enforced in this phase. V3 creates users, a unique email index via the constraint and a separate plan foreign-key index. PostgreSQL assigns TIMESTAMPTZ defaults on insertion. Java maps creation time to Instant. Future update operations must advance updated_at.

```mermaid
erDiagram
    plans ||..o{ users : governs
    plans {
        BIGINT id PK
        TEXT name UK
        INTEGER refill_rate
        INTEGER burst_capacity
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }
    users {
        BIGINT id PK
        TEXT name
        TEXT email UK
        TEXT password_hash
        TEXT role
        BIGINT plan_id FK
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }
```

The [full conceptual model](ENGINEERING_BLUEPRINT.md#postgresql-data-model) also describes API keys added in V4 and future routes and logs. There is no plan management endpoint in Phase 3.

## Security concepts and interview revision

Each example refers to the implementation in [the Java feature packages](../src/main/java/com/ratelimitx).

### Identity and authorization

| Concept and project mechanism | Decision and trade-off | Interview question and answer |
| --- | --- | --- |
| Authentication establishes identity. Authorization decides if that identity may act. Login verifies a password and the admin route checks permissions. | Separating checks avoids trusting any authenticated user with all operations. It requires explicit endpoint rules. | Can a valid JWT fail? Yes, a USER receives 403 on the admin list. |
| Spring Security provides request filters, authentication providers and authorization rules. SecurityConfig installs one servlet SecurityFilterChain. | Standard filters handle bearer parsing and context cleanup consistently. Custom controller checks would need repetition and can miss paths. Rule order matters. | Why default deny? A new endpoint stays inaccessible until reviewed. |
| AuthenticationManager delegates credentials to a provider. ProviderManager uses DaoAuthenticationProvider, UserService and PasswordEncoder here. | Framework verification handles unknown users and password matching. Manual comparisons risk enumeration and timing mistakes. | Who signs the JWT? TokenService calls the encoder only after successful authentication. |
| SecurityContext holds the current Authentication. The principal identifies the caller. Authorities describe permissions. JWT sub becomes the principal name and role ADMIN becomes ROLE_ADMIN. | A request-scoped identity removes client-controlled ID selection. Context does not automatically follow arbitrary worker threads. | Why use ID as subject? It stays stable if the email changes. |
| Role-based access control groups permissions by role. The admin rule uses hasRole("ADMIN"). | Two roles fit the current policy. Per-resource rules offer finer control but increase complexity. | Does role replace ownership? No. The profile query uses only the current subject. |
| HTTP 401 indicates absent or invalid authentication. HTTP 403 means an authenticated request is forbidden. | Separate responses guide clients. Wrong passwords and unknown accounts deliberately share one login error. | Why can registration return 409? Duplicate signup is a distinct product requirement with an enumeration trade-off. |

### Passwords and tokens

| Concept and project mechanism | Decision and trade-off | Interview question and answer |
| --- | --- | --- |
| Password hashing is a one-way verification process. PasswordEncoder encodes at registration and matches through the provider at login. | Reversible encryption would make passwords recoverable if a decryption key leaked. Hashes still permit offline guessing. | Can the server recover a lost password? No. Reset would require a separate feature. |
| BCrypt generates a fresh salt for each hash and embeds it with an adaptive cost. The configured work factor is 12. | Random salts prevent reuse of precomputed hashes. Increasing cost slows guessing and consumes CPU on valid requests. Argon2id is a memory-hard alternative. | Why avoid SHA-256 for passwords? Fast hashes make guesses cheap. High-entropy random API keys have a different threat model. |
| BCrypt accepts bounded byte input. Registration counts code points for the minimum and UTF-8 bytes for the maximum. | Rejecting oversized input prevents distinct passwords from sharing a truncated prefix. It also limits long Unicode passphrases. | Can 37 characters be too long? Yes, 37 copies of é require 74 UTF-8 bytes. |
| A signed JWT contains Base64URL header, payload and signature segments. The header identifies HS256. Claims contain iss, sub, iat, exp and role. | The signature authenticates the header and payload. Encoding is readable. Encryption such as JWE adds confidentiality and key-management complexity. Use HTTPS and omit personal data. | Can a client read the role? Yes. Editing it invalidates the signature. |
| HS256 uses a shared HMAC key. RS256 uses a private signing key and public verification key. JwtConfig pins HS256 independently of the token header. | A single trusted application can share one secret. Every verifier can also mint tokens. RS256 better separates independently trusted verifiers. | Why validate issuer as well as signature? It rejects tokens minted for a different issuer using the same key. |
| Stateless access tokens carry authentication evidence on each request. A session instead stores server-side authentication behind an opaque identifier. | No shared login session is needed across replicas. Role claims remain valid until expiry even if the database changes. Profile retrieval still uses PostgreSQL. | Is logout immediate? Discarding a token removes that client copy only. There is no denylist. |
| Access tokens authorize API calls. A refresh token could obtain another access token without a new password check. | A 30-minute access token limits the replay window. Reauthentication is required after expiry. Refresh rotation and theft detection are deferred. | What happens on key replacement? Tokens signed with the old key fail. Coordinate replica settings and clocks. |

### Data integrity and request boundaries

| Concept and project mechanism | Decision and trade-off | Interview question and answer |
| --- | --- | --- |
| DTOs define allowed input and output fields. Entities map persistent data. Registration accepts three fields and UserView omits passwordHash. | Explicit mapping adds code but avoids mass assignment, lazy serialization and accidental credential disclosure. | Why reject an extra role field? The server alone chooses the role and rejecting the field makes misuse visible. |
| A transaction commits related work together. Registration inserts and reads the profile within UserService.register. | A missing FREE plan causes a constraint failure instead of a partially assigned account. Long transactions can occupy pool slots during hashing. | Why avoid a separate plan API? The insert selects FREE directly and no policy changes are needed. |
| Database uniqueness arbitrates competing inserts. PostgreSQL ON CONFLICT (email) DO NOTHING returns zero affected rows to the loser. | An existence check alone races across threads and replicas. Targeted conflict handling avoids translating unrelated SQL errors into duplicate responses, at the cost of PostgreSQL-specific SQL. | What happens to two identical signups? One commits with 201, one receives 409. |
| Bootstrap provisions a trusted administrator from validated startup settings through the same insert constraint. | Controlled deployment access avoids public admin registration. A matching USER prevents startup and requires operator review. | Why avoid an upsert that updates the role? It could grant admin access to an existing untrusted user. |
| CSRF exploits automatically attached browser credentials. CORS controls whether browser scripts may read cross-origin responses. | Only the stateless management API ignores CSRF checks. The bearer header must be supplied explicitly. No wildcard CORS policy is installed. Cookie authentication would require revisiting CSRF. | Can CORS secure an endpoint against command-line clients? No. Server authorization remains necessary. |
| Jakarta Validation rejects invalid DTOs before business logic. ApiErrors maps exceptions to a safe ProblemDetail representation. | Generic messages reduce disclosure but give less field-level guidance. A controller-only handler misses failures before MVC dispatch. | Why configure a security entry point and access-denied handler? The filter chain can reject requests before a controller is called. |

## Scope and evidence

Local tests use real PostgreSQL and Redis, random test signing material and HTTP requests through Spring Security. A synthetic token in the rejection test isolates signature, issuer and algorithm validation. The successful administrator path separately uses a real password login. Tests exercise no frontend or public deployment.

Phase 4 adds key and plan management. The [Phase 5 gateway](GATEWAY.md) adds a separate API key chain. The [distributed limiter](DISTRIBUTED_LIMITING.md) handles quotas. [Analytics](ANALYTICS.md) uses owner JWT scope or ADMIN access. Dashboards remain deferred. Refresh tokens, token revocation, session distribution, password reset, automatic key rotation and browser integration are outside this implementation. HS256 relies on trusted replicas and synchronized time. The decoder allows no timestamp grace period.


### Final review notes

- The header and claims in a token are readable. A decoded example is `{"alg":"HS256"}` with `{"sub":"42","role":"USER","iss":"ratelimitx","iat":1800000000,"exp":1800001800}`. Only the server verifies the signature. Decoding alone grants no trust.
- A configured `JWT_LIFETIME=5m` returned `expiresIn=300` during isolated startup verification. The service accepts whole seconds so the response and signed expiry agree. Keep clocks synchronized because this decoder uses zero skew.
- An anonymous GET of the health endpoint showed only aggregate status and health group names. A request with an unrelated Origin received no Access-Control-Allow-Origin header. The browser cannot use CORS to obtain a protected response without authorization.
- For the library contracts behind these choices, see [Spring Security JWT validation](https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html), [HTTP 401 challenges](https://www.rfc-editor.org/rfc/rfc9110.html#name-401-unauthorized) and the [OWASP password storage guidance](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html).

**Interview question — Why test a second startup when a unique constraint already exists?** Uniqueness prevents a second row. An upsert could still reset the existing administrator password. Restarting with a different configured password, checking the stored hash and logging in with the original credential verifies both invariants.
