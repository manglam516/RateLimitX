# Phase 4 — API keys, plans and policies

**Implemented and verified locally.** The Control Plane can issue, inspect and revoke keys, read plans and administer their limits and assignments. The internal authentication service resolves a key to an immutable user policy. The [Phase 5 gateway](GATEWAY.md) now calls that same service for routed requests. The [Phase 6 limiter](TOKEN_BUCKET.md) provided the local reference. [Redis admission](DISTRIBUTED_LIMITING.md) now uses the same lookup with V6 revision fields.

Use the [startup instructions](../README.md#local-development) and [JWT login and administrator guide](CONTROL_PLANE_SECURITY.md). This phase adds no environment variables. Flyway applies [V4](../src/main/resources/db/migration/V4__create_api_keys.sql) automatically. Use HTTPS outside local development. Keep keys and JWTs out of URLs, logs, screenshots, chat, key names and source control.

## Management API

All seven operations require a valid management JWT. The examples use fictional IDs, abbreviated headers and placeholder credentials. The sample actor owns key 17. Another actor with the ADMIN role performs the two administrative updates. Look up IDs in the appropriate list before using them.

| Method and path | Access | Success | Important failures |
| --- | --- | --- | --- |
| POST `/api/v1/keys` | Authenticated owner | 201 with one-time credential | 400 invalid name or extra fields |
| GET `/api/v1/keys` | Authenticated owner | 200 page including revoked keys | 400 invalid pagination |
| GET `/api/v1/keys/{id}` | Owner | 200 metadata | 404 absent or foreign |
| DELETE `/api/v1/keys/{id}` | Owner | 204 including repeat calls | 404 absent or foreign |
| GET `/api/v1/plans` | Authenticated | 200 current plans in ID order | 401 missing or invalid JWT |
| PATCH `/api/v1/admin/plans/{id}` | ADMIN | 200 updated limits | 400 invalid patch, 403 USER, 404 missing plan |
| PATCH `/api/v1/admin/users/{id}/plan` | ADMIN | 200 updated profile | 400 invalid input, 403 USER, 404 missing user or plan |

### Create and save once

```http
POST /api/v1/keys HTTP/1.1
Authorization: Bearer <owner-jwt>
Content-Type: application/json

{"name":"  CI runner  "}

HTTP/1.1 201 Created
Cache-Control: no-store
Content-Type: application/json

{"id":17,"name":"CI runner","keyPrefix":"rlx_AAAAAAAA","createdAt":"2026-12-16T11:00:00Z","apiKey":"<copy-once-to-a-secret-store>"}
```

The only input is a JSON string named `name`. After stripping surrounding whitespace it must be nonblank, contain no control characters and fit 100 Java string units. The owner comes from the verified JWT subject. Duplicate names are allowed. There is no per-plan key count limit.

Save the value immediately in a private secret store. A failed delivery after commit can leave an active key the client never received. List metadata and revoke the orphan before issuing a replacement. A repeated POST creates another independent credential.

### List and inspect

```http
GET /api/v1/keys?page=0&size=20 HTTP/1.1
Authorization: Bearer <owner-jwt>

HTTP/1.1 200 OK
Content-Type: application/json

{"keys":[{"id":17,"name":"CI runner","keyPrefix":"rlx_AAAAAAAA","createdAt":"2026-12-16T11:00:00Z","revokedAt":null,"status":"ACTIVE"}],"page":0,"size":20,"totalElements":1}
```

The default page is 0 and the default size is 20. Size must be 1–100. Negative pages and offsets exceeding the integer range return 400. The sort is ascending ID. The page query and any count query both restrict the owner.

```http
GET /api/v1/keys/17 HTTP/1.1
Authorization: Bearer <owner-jwt>

HTTP/1.1 200 OK
Content-Type: application/json

{"id":17,"name":"CI runner","keyPrefix":"rlx_AAAAAAAA","createdAt":"2026-12-16T11:00:00Z","revokedAt":null,"status":"ACTIVE"}
```

### Revoke

```http
DELETE /api/v1/keys/17 HTTP/1.1
Authorization: Bearer <owner-jwt>

HTTP/1.1 204 No Content
```

Subsequent owner reads include a timestamp and `"status":"REVOKED"`. The same DELETE still returns 204 with no body. Neither read endpoint ever returns the raw key or digest. Rotation today is a manual sequence. Create a replacement, transfer it securely, switch clients and revoke the previous key. For a suspected compromise, prioritize immediate revocation. There is no dedicated rotation endpoint.

### Read and change a plan

```http
GET /api/v1/plans HTTP/1.1
Authorization: Bearer <owner-jwt>

HTTP/1.1 200 OK
Content-Type: application/json

[{"id":1,"name":"FREE","refillRate":1,"burstCapacity":10},{"id":2,"name":"PRO","refillRate":10,"burstCapacity":50},{"id":3,"name":"ENTERPRISE","refillRate":100,"burstCapacity":200}]
```

The example shows initial seed values. GET always reads the current rows. Updating a shared plan changes the effective policy for every user currently assigned to that plan.

```http
PATCH /api/v1/admin/plans/2 HTTP/1.1
Authorization: Bearer <admin-jwt>
Content-Type: application/json

{"refillRate":30}

HTTP/1.1 200 OK
Content-Type: application/json

{"id":2,"name":"PRO","refillRate":30,"burstCapacity":50}
```

Send either or both fields. Only JSON integers from 1 to 1,000,000 inclusive are accepted. Explicit nulls, decimals, strings, zero, negative numbers, unsupported fields and empty patches are rejected. Identity and name are immutable. The upper bound is a conservative application choice. A future millisecond representation scaled by 1,000 would keep a single scaled value within one billion. This bound alone cannot guarantee safe elapsed-time arithmetic. Future Lua logic must still cap elapsed time and define rounding.

### Assign a user

```http
PATCH /api/v1/admin/users/42/plan HTTP/1.1
Authorization: Bearer <admin-jwt>
Content-Type: application/json

{"planId":2}

HTTP/1.1 200 OK
Content-Type: application/json

{"id":42,"name":"Ada","email":"ada@example.org","role":"USER","plan":"PRO","createdAt":"2026-12-16T10:00:00Z"}
```

The plan ID must be a positive JSON integer fitting a BIGINT. The service locks the user, resolves the requested plan, changes only the assignment and update timestamp, and returns the existing profile DTO. Reassignment to the same plan leaves the timestamp unchanged. Existing keys and management tokens continue to work. JWT claims carry identity and role. Plan values are always obtained from PostgreSQL.

### Failure example

An authenticated caller asking for a foreign key and one asking for a nonexistent key receive the same status and detail. The instance path reflects the caller's own request.

```http
HTTP/1.1 404 Not Found
Content-Type: application/problem+json

{"title":"Not Found","status":404,"detail":"Not Found","instance":"/api/v1/keys/17"}
```

The [shared error contract](CONTROL_PLANE_SECURITY.md#errors) also covers 400, 401, 403 and unexpected failures. No public API accepts arbitrary keys for validation.

## Credential design and flows

### Generation and persistence

```mermaid
flowchart TD
    A["Verified JWT subject and validated name"] --> B["SecureRandom generates 32 bytes"]
    B --> C["rlx_ plus unpadded Base64URL"]
    C --> D["SHA-256 over the entire UTF-8 key"]
    C --> E["First 12 characters for display"]
    D --> F["Insert digest, prefix, owner, name and timestamp"]
    E --> F
    F --> G{"Row inserted?"}
    G -->|Yes| H["Read saved metadata and commit"]
    H --> I["201 with raw key once and no-store"]
    G -->|Hash conflict| J{"Attempts below three?"}
    J -->|Yes| B
    J -->|No| K["Fail without disclosing any key"]
```

The [generator](../src/main/java/com/ratelimitx/apikey/ApiKeyGenerator.java) reuses SecureRandom. A fresh MessageDigest per computation avoids sharing mutable digest state across request threads.

```java
byte[] bytes = new byte[32];
random.nextBytes(bytes);
String raw = "rlx_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
String hash = HexFormat.of().formatHex(
        MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
```

Thirty-two random bytes encode to 43 unpadded characters. The four-character marker makes a 47-character credential. The display prefix exposes eight random characters, equivalent to 48 bits. Given that prefix, 208 random bits remain unknown under uniform generation. Prefix collisions are possible. The digest covers the marker and suffix. The key exists transiently in process memory and the successful response. Java strings cannot be reliably wiped. Disable response-body capture in external proxies and tracing systems.

### Lifecycle

```mermaid
stateDiagram-v2
    [*] --> Active: create
    Active --> Active: read metadata
    Active --> Revoked: owner DELETE
    Revoked --> Revoked: repeat DELETE or read
```

Creating a replacement is a separate lifecycle. The old key stays active until revoked. A revocation blocks subsequent lookups after commit. It cannot cancel a request that already passed authentication.

### Internal authentication

```mermaid
flowchart TD
    A["Internal caller supplies key"] --> B{"47 characters, marker and canonical Base64URL?"}
    B -->|No| X["Generic invalid key"]
    B -->|Yes| H["Digest full key"]
    H --> J["Indexed active hash lookup joined to user and plan"]
    J --> K{"Matching active row?"}
    K -->|No| X
    K -->|Yes| I["ApiKeyIdentity with key ID and immutable policy"]
```

[ApiKeyAuthenticationService](../src/main/java/com/ratelimitx/apikey/ApiKeyAuthenticationService.java) rejects invalid syntax before querying PostgreSQL. Re-encoding catches noncanonical trailing Base64 bits. `BadCredentialsException` uses the same message for unknown, malformed and revoked credentials. Database failures are separate operational errors. The future Phase 5 filter will need to adapt this service to HTTP. It is not registered in the JWT filter chain.

### Ownership authorization

```mermaid
flowchart TD
    R["GET or DELETE a key ID"] --> A{"Valid management JWT?"}
    A -->|No| N["401"]
    A -->|Yes| Q["Constrain by requested ID and JWT subject"]
    Q --> F{"Owned key exists?"}
    F -->|No| X["404 for absent or foreign"]
    F -->|Yes| Y["200 metadata or 204 revocation"]
```

A role alone cannot prove ownership. Administrator privileges allow policy changes, with no override for reading or revoking another owner's keys. The owner predicate is part of the query.

### Atomic soft revocation

```mermaid
flowchart TD
    A["Owner and key ID"] --> U["Conditional UPDATE where revoked_at is null"]
    U --> D{"One row changed?"}
    D -->|Yes| S["204"]
    D -->|No| E{"Same owner and ID exist?"}
    E -->|Yes| S
    E -->|No| N["404"]
```

The first transaction sets the timestamp. A second concurrent update waits for the row, then reevaluates the null predicate under PostgreSQL READ COMMITTED. The owner-scoped existence check handles repeat requests. Revocation uses the database clock with a creation-time floor.

## Policy architecture

### User-to-plan relationship

```mermaid
flowchart LR
    U1["User 42"] -->|plan_id| P["PRO"]
    U2["User 91"] -->|plan_id| P
    U3["User 7"] -->|plan_id| F["FREE"]
```

Many accounts may share configuration. Runtime balances will remain independent by user. A plan has no billing behavior.

### Authoritative resolution

```mermaid
flowchart LR
    K["Active key digest"] --> U["Owner ID from api_keys"]
    U --> P["Current users.plan_id"]
    P --> V["Current refill_rate and burst_capacity"]
    V --> R["Validated RateLimitPolicy"]
```

[ApiKeyRepository.resolveActiveKey](../src/main/java/com/ratelimitx/apikey/ApiKeyRepository.java) uses a single Hibernate projection to resolve identity and policy. The join follows the current foreign keys. It does not load full user entities, password hashes or a collection of keys. There is no separate policy table or cache. This single query also avoids assembling a policy from multiple read snapshots.

```java
ApiKeyIdentity identity = authentication.authenticate(rawKey);
RateLimitPolicy policy = identity.policy();
long quotaOwner = policy.userId();
```

### Multiple keys and one user policy

```mermaid
flowchart LR
    K1["Key 17"] --> U["User 42"]
    K2["Key 18"] --> U
    U --> P["One effective policy for user 42"]
    P -.-> B["Future Redis key ratelimit:user:42"]
    K3["Key 19"] --> V["User 91"]
    V -.-> C["Future Redis key ratelimit:user:91"]
```

The proposed key is `ratelimit:user:{userId}`. Giving each key a separate balance would multiply a user's allowance with each credential created. Using the plan ID would instead merge unrelated customers. No Redis buckets, refill calculations or Lua operations exist in Phase 4.

### Administrative writes

```mermaid
flowchart TD
    A["PATCH with valid JWT"] --> B{"ADMIN?"}
    B -->|No| F["403"]
    B -->|Yes| C{"Valid payload?"}
    C -->|No| E["400"]
    C -->|Yes| T{"Change type"}
    T -->|Plan limits| P["Lock plan and merge supplied fields"]
    T -->|Assignment| U["Lock user and resolve target plan"]
    P --> R{"Required rows found?"}
    U --> R
    R -->|No| M["404"]
    R -->|Yes| S["Commit and return DTO"]
    S --> N["Next authentication reads committed policy"]
```

Pessimistic write locks serialize edits to a row. Two separate changes to refill rate and burst capacity survive in either order. Two edits to the same field are serialized with the last writer winning. There is no client version check. An optimistic version or ETag could reject stale edits but would require conflict handling. Keep transactions short to avoid long waits.

### Implemented database schema

```mermaid
erDiagram
    plans ||..o{ users : governs
    users ||..o{ api_keys : owns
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
    api_keys {
        BIGINT id PK
        BIGINT user_id FK
        VARCHAR name
        VARCHAR key_hash UK
        VARCHAR key_prefix
        TIMESTAMPTZ created_at
        TIMESTAMPTZ revoked_at
    }
```

V4 stores a lowercase hexadecimal digest in VARCHAR(64) with a format check. PostgreSQL supplies the unique index automatically. The (user_id, id) index supports bounded ordered pages for a single owner. An extra hash index would duplicate writes. Revoked rows remain referenced and take space. The earlier conceptual CHAR(64) design was refined to VARCHAR(64) with exact format validation.

## Interview revision

| Concept and problem | RateLimitX mechanism, alternative and trade-off | Interview question and concise answer |
| --- | --- | --- |
| API keys and JWTs establish client identity. | An opaque key is a randomly issued bearer credential for future gateway clients. A signed JWT authorizes management calls. Database lookup supports revocation. A self-contained JWT can avoid that lookup but may carry stale claims. | Can a key mint other keys? No. POST keys requires a management JWT. |
| Control Plane and Data Plane separate configuration from traffic. | The same monolith now manages credentials and policies. The eventual traffic filter will call the internal service. Separate deployables could scale independently but introduce operational work. | Is gateway authentication live? No, only its internal lookup exists. |
| Entropy measures uncertainty. Predictable generation weakens brute-force resistance. | SecureRandom supplies 256 random bits. Ordinary Random is intended for simulation and predictable sequences. A user ID or timestamp adds little uncertainty. | Does generating 100 distinct keys prove randomness? No. The sample catches obvious repetition. Security relies on the generator and secret handling. |
| Encoding represents bytes as text. Hashing creates a digest. Encryption supports recovery with a key. | Base64URL avoids padding and the plus and slash characters of ordinary Base64. SHA-256 supports equality lookup. Encryption would create another key to protect and enable raw recovery after compromise. | Is the suffix confidential because it is encoded? No. Anyone with the value can use it. |
| SHA-256 is a deterministic 256-bit digest. BCrypt is a salted adaptive password hash. | A fast indexed digest works for random credentials. Human passwords need slow verification. BCrypt would require candidate selection and a costly comparison on each future request. | Why no per-key salt? Independent random inputs already resist precomputation. Random salts complicate direct indexed lookup. |
| One-time visibility limits later disclosure. Prefixes help operators distinguish labels. | Only a committed creation response carries the secret, with no-store. Reversible storage would support retrieval but expand exposure. | Can a prefix authenticate or uniquely identify a row? No. Use the row ID for owner operations and the full digest for authentication. |
| An index accelerates access and a unique constraint arbitrates concurrent collisions. | The digest index supports exact lookup. An insert conflict returns zero without aborting the transaction. At most three attempts are allowed. Retrying an exception inside a failed transaction would be unsafe. | Why avoid scanning by prefix? It is nonunique and would require additional verification. |
| Ownership authorization prevents IDOR, a missing object permission check that enables horizontal privilege escalation. | RBAC restricts global admin writes. Key queries also use the caller's ID. Random resource IDs can obscure records but cannot replace an ownership check. | Why 401, 403 or 404? Missing identity gets 401, an authenticated non-admin gets 403 on administrative writes, and foreign keys look absent with 404. |
| Pagination bounds work and response size. | Page and size use an indexed ID order. Offset paging is easy for dashboards but deep offsets and counts cost more than keyset paging. | Can concurrent edits move rows? Revocation retains rows and ID order. Pages are still separate database snapshots. |
| Soft deletion records invalidation. Idempotence means a repeat has the same durable effect. | Conditional updates preserve the first revocation time. Hard deletion saves space but loses history. Rotation overlaps two keys briefly to support migration. | Is rotation atomic? No. Clients must switch before planned revocation. |
| A plan describes shared limits. A policy is a user-specific immutable snapshot. | FREE refills at one token per second with capacity ten. Sixty tokens per minute is the sustained rate. A fixed window would count requests against a time boundary. | Can a full bucket permit an immediate burst? In the planned limiter, yes. Capacity caps accumulated credit. No runtime enforcement exists yet. |
| PostgreSQL is the policy source of truth. Caching trades reads for invalidation complexity. | Each authentication reads current key, user and plan data. A cache could lower latency while serving revoked keys or stale plan data until invalidated. | Why does reassignment work without rotating a key? The key references its owner and the owner references the current plan. |
| PATCH changes selected fields. PUT conventionally replaces a representation. | PATCH preserves omitted limits. Row locks protect the read and merge. Optimistic writes would detect concurrent changes with a version check but require retries. | What if an admin sends null? The request fails with 400. Omission alone means unchanged. |

## Verification and remaining work

Run `./mvnw clean verify` with Java 21 and Docker. The [HTTP integration suite](../src/test/java/com/ratelimitx/KeysAndPlansTests.java) logs in through the real security chain. It checks owner isolation, revocation races, policy changes, invalid inputs and PostgreSQL constraints. The internal service is called directly because the gateway filter is intentionally absent.

The policy returned is a snapshot. A revocation or policy change committed after the lookup does not retroactively alter that snapshot. Local balance transitions are defined in the [Token Bucket guide](TOKEN_BUCKET.md). Redis time, precision, TTL and atomicity are described in the [distributed guide](DISTRIBUTED_LIMITING.md). No performance target has been measured.

## Final review and regression evidence

| Failure mode | Cause and response | Evidence |
| --- | --- | --- |
| A credential could reappear in a list | A caller could paste it into the persistent label. Creation rejects names containing a complete RateLimitX key or 64 hexadecimal characters. This can reject legitimate identifiers and cannot detect arbitrary secrets. | HTTP tests exercise both patterns. Keep labels descriptive, for example `inventory reader`. |
| Database diagnostics could disclose a digest | A failing row can be included in JDBC exception details. Hikari passes `logServerErrorDetail=false` to [pgJDBC](https://jdbc.postgresql.org/documentation/use/). This reduces diagnostic detail. Independently restrict server logs, SQL bind tracing and HTTP body capture. | A test-only PostgreSQL check forced a failed insert. The client received a generic 500, no row persisted and captured application logs contained neither key nor digest. |
| Repeated collisions could block issuance | A unique constraint exception would abort the transaction. Targeted conflict handling permits another attempt and caps total attempts at three. | A test-only trigger substituted an existing digest once, then in a separate case on every attempt. Issuance recovered in the first case and failed safely in the second. |
| Policy reads could grow with the number of associations | Project the required identity and policy fields in one join. Page metadata independently. | Hibernate statistics verified one authentication query and at most two queries for a page. An isolated PostgreSQL plan check with sequential scans discouraged confirmed the unique index is usable. The planner can prefer a scan on small tables. |

**Interview question — Why inject a conflict instead of generating millions of keys?** A deterministic database fixture exercises the actual uniqueness constraint and retry boundary. A small sample of independent keys says little about entropy or collision handling.
