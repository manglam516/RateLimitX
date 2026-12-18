# RateLimitX engineering blueprint

Phase 1 defines the design. Phase 2 has verified local infrastructure and application connectivity. Phase 3 has locally implemented plans, users and the four management endpoints described in the [security guide](CONTROL_PLANE_SECURITY.md). Local verification covers migrations, registration, login, bootstrap, authorization, health and negative security cases. Phase 4 adds [API key and plan management](API_KEYS_AND_POLICIES.md) with internal policy resolution. Phase 5 implements [route administration and API key forwarding](GATEWAY.md) locally. Phase 6 adds [local admission control](TOKEN_BUCKET.md). Phase 7 adds [Redis enforcement](DISTRIBUTED_LIMITING.md). Phase 8 implements [metadata logging and analytics](ANALYTICS.md) locally. See the [roadmap](DEVELOPMENT_ROADMAP.md) for sequencing and [architecture decisions](ARCHITECTURE_DECISIONS.md) for trade-offs.

## Objective and scope

Authenticate API clients, enforce a shared user quota across gateway replicas, forward legitimate requests and reject excess traffic immediately. Give users and administrators dashboards for management and usage analytics. Prioritize distributed correctness, simplicity, security and measurable performance.

Product Service and Order Service are lightweight mocks. Subscription plans carry policy only. Billing, Kubernetes, Kafka, Redis Cluster, additional microservices, complex observability infrastructure and unrelated business logic are outside scope. IP restrictions, endpoint-specific limits and additional algorithms are optional future work outside the completion criteria.

## Functional requirements

| ID | Required behavior |
| --- | --- |
| FR01 | Register users and issue JWTs on successful login. |
| FR02 | Enforce USER and ADMIN permissions. |
| FR03 | Allow multiple named API keys per user. Generate keys and revoke them by setting a timestamp, retaining the row. |
| FR04 | Assign FREE on registration. Only administrators may change plan limits or user assignments. |
| FR05 | Authenticate gateway traffic by API key and resolve its owner. |
| FR06 | Let administrators configure multiple backend routes. Disable routes on removal and strip the matched prefix before forwarding. |
| FR07 | Implement a custom Token Bucket with one token per admitted request. Upstream failures never refund tokens. |
| FR08 | Share one Redis bucket per user across keys, routes and instances. |
| FR09 | Atomically refill, validate and consume tokens in Lua. |
| FR10 | Reject excess traffic immediately with HTTP 429, rate-limit headers and Retry-After. |
| FR11 | Collect request metadata only. |
| FR12 | Provide usage summaries and usage data for users and administrators. |
| FR13 | Provide user and admin dashboards with corresponding management and analytics permissions. |

## Non-functional requirements

| Concern | Design and acceptance intent |
| --- | --- |
| Performance | Unverified targets of at least 1,000 requests/s and P95 gateway overhead ≤ 10 ms under a documented workload. |
| Scale and correctness | Scale identical gateways horizontally. Shared Redis state and atomic consumption must prevent quota violations under concurrency. |
| Availability | Fail closed with HTTP 503 when Redis is unavailable. Analytics failures must never block gateway traffic. |
| Security | Authenticate each surface separately, authorize operations and protect secrets and upstream destinations. |
| Maintainability | Use feature modules and automated unit, integration and concurrency tests. |
| Operations | Reproduce deployment with Docker Compose. Provide health checks, metrics and structured logs. |
| Analytics | Use bounded asynchronous collection, batched PostgreSQL writes and configurable retention defaulting to 7 days. Accept possible loss during failures or saturation. |

## Architecture

The modular monolith has two logical planes in one deployable application. Start with one instance and direct traffic. In the later topology Nginx balances traffic across identical copies of the application shown below. Each copy shares the same PostgreSQL and Redis services.

```mermaid
flowchart LR
    UI["User and admin dashboards"] --> N["Nginx"]
    Client["API client"] --> N
    subgraph App["Spring Boot application per replica"]
        C["Control Plane"]
        D["Data Plane"]
        Q["Bounded metadata queue"]
        W["Batch writer"]
        D -->|Try enqueue| Q --> W
    end
    N -->|Management| C
    N -->|Gateway| D
    C --> PG[("Shared PostgreSQL")]
    D -->|Routes, keys, users and plans| PG
    W --> PG
    D -->|Atomic decision| R[("Shared Redis")]
    D --> P["Product Service"]
    D --> O["Order Service"]
```

| Responsibility | Feature packages |
| --- | --- |
| Control Plane | `auth` handles registration and login, `user` manages users, `apikey` manages keys, `plan` manages policies, `route` manages destinations and `analytics` exposes usage. |
| Data Plane | `gateway` matches routes, authenticates keys through feature services, resolves users and plans, forwards traffic and collects metadata. `ratelimit` owns the distributed decision. `analytics` handles persistence. |
| Shared | `config` holds application configuration and `common` holds small shared types. |

Organize by feature. Custom Spring Cloud Gateway Server MVC filters coordinate the request path. The built-in limiter is excluded as the primary implementation.

### Request lifecycle

```mermaid
flowchart TD
    A["Gateway request"] --> B{"Enabled route matched?"}
    B -->|No| C["404"]
    B -->|Yes| D{"Valid active API key?"}
    D -->|No| E["401"]
    D -->|Yes| F["Resolve user and plan"]
    F --> G{"Redis Lua decision"}
    G -->|Unavailable| H["503"]
    G -->|Denied| I["429 with Retry-After"]
    G -->|Allowed| J["Strip prefix and credentials"]
    J --> K["Forward to approved mock service"]
    K --> L["Upstream response, 502 or 504"]
    C --> M["Finalize response and try nonblocking metadata enqueue"]
    E --> M
    H --> M
    I --> M
    L --> M
    M --> Z["Return response"]
```

A required lookup that cannot run because its dependency is unavailable also yields 503. Attach quota headers when a decision exists. Never wait for analytics persistence. An admitted request spends its token even if the backend times out.

### Planned stack

| Area | Technologies |
| --- | --- |
| Application | Java 21, Spring Boot, Spring Cloud Gateway Server MVC, Spring Security, Maven |
| Persistence | Spring Data JPA, PostgreSQL, Flyway |
| Distributed decisions | Spring Data Redis, Redis, Lua |
| Dashboards | React and TypeScript |
| Operations | Docker Compose, Nginx, Spring Boot Actuator |
| Verification | JUnit, Testcontainers, k6, GitHub Actions |

The [Step 2 verification notes](DEVELOPMENT_ROADMAP.md#phase-2-step-2-verification) record the resolved Java application dependencies. The [local PostgreSQL and Redis environment](DEVELOPMENT_ROADMAP.md#phase-2-step-3-local-infrastructure) is verified. Spring Boot connections and isolated infrastructure tests have passed locally. Frontend setup remains planned.

## PostgreSQL data model

Of the five business tables, V2 and V3 provide plans and users. V4 adds api_keys. Routes and request logs will be introduced with their features. Flyway maintains a separate history table. Each business table has an auto-generated `id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY`. All columns are required unless explicitly marked nullable. Use `TIMESTAMPTZ` for every timestamp and UTC for storage conventions, comparisons and API serialization. The following constraints form the proposed initial schema.

| Table | Columns besides id | Constraints and meaning |
| --- | --- | --- |
| users | `name TEXT`, `email TEXT`, `password_hash TEXT`, `role TEXT`, `plan_id BIGINT`, `created_at TIMESTAMPTZ`, `updated_at TIMESTAMPTZ` | Trim and lowercase email before lookup and storage. Enforce unique normalized email. Restrict role to USER or ADMIN. plan_id references plans.id. |
| plans | `name TEXT`, `refill_rate INTEGER`, `burst_capacity INTEGER`, `created_at TIMESTAMPTZ`, `updated_at TIMESTAMPTZ` | Unique name. CHECK refill_rate > 0 and burst_capacity > 0. |
| api_keys | `user_id BIGINT`, `name VARCHAR(100)`, `key_hash VARCHAR(64)`, `key_prefix VARCHAR(12)`, `created_at TIMESTAMPTZ`, `revoked_at TIMESTAMPTZ` (nullable) | user_id references users.id. Unique hexadecimal SHA-256 digest. Null revoked_at means active. Display prefixes need not be unique. |
| routes | `name TEXT`, `path_prefix TEXT`, `target_url TEXT`, `enabled BOOLEAN`, `created_at TIMESTAMPTZ`, `updated_at TIMESTAMPTZ` | Unique path_prefix. Disabled rows retain their prefix and history. |
| request_logs | `user_id BIGINT` (nullable), `route_id BIGINT` (nullable), `method TEXT`, `status_code SMALLINT`, `latency_ms NUMERIC(12,3)`, `outcome TEXT`, `created_at TIMESTAMPTZ` | user_id references users.id when identified. route_id references routes.id when matched. CHECK status_code between 100 and 599 and latency_ms ≥ 0. |

```mermaid
erDiagram
    plans ||..o{ users : governs
    users ||..o{ api_keys : owns
    users |o..o{ request_logs : generates
    routes |o..o{ request_logs : matches
    plans {
        BIGINT id PK
        TEXT name UK
        INTEGER refill_rate
        INTEGER burst_capacity
    }
    users {
        BIGINT id PK
        TEXT email UK
        BIGINT plan_id FK
    }
    api_keys {
        BIGINT id PK
        BIGINT user_id FK
        VARCHAR key_hash UK
    }
    routes {
        BIGINT id PK
        TEXT path_prefix UK
    }
    request_logs {
        BIGINT id PK
        BIGINT user_id FK
        BIGINT route_id FK
    }
```

The ER diagram highlights relationships and keys. Dashed lines indicate that each child has its own primary key independent of the parent key. Flyway will seed these plans.

| Plan | Refill in tokens/s | Burst capacity in tokens |
| --- | ---: | ---: |
| FREE | 1 | 10 |
| PRO | 10 | 50 |
| ENTERPRISE | 100 | 200 |

## Distributed Token Bucket

Use the Redis Hash `ratelimit:user:USER_ID`, replacing USER_ID with the resolved PostgreSQL user ID. For example, both keys belonging to user 42 address `ratelimit:user:42`. Store `tokens` in microtokens and `last_refill_ms` with `sub_ms`, rate, capacity, plan ID and both revisions. No replica-local allowance is added.

For each authenticated request, one Lua invocation performs steps 1–4 atomically. The gateway acts on the result in step 5.

1. Read Redis server time and bucket state. A missing bucket starts full at the current time.
2. Derive nonnegative elapsed seconds from the high-water timestamp including the microsecond remainder. Refill using the previously observed policy before reconciling the current one.

   ```text
   availableTokens = min(capacity, previousTokens + elapsedSeconds * refillRate)
   ```

3. If at least one token is available, consume exactly one. Otherwise deny immediately without consuming. Keep tokens between zero and capacity inclusive and retain fractional progress.
4. Save the balance and refill timestamp, refresh expiry and return the decision and quota metadata. Compute TTL with real division before rounding up. A conservative TTL in seconds is at least `ceil(capacity / refillRate)` from each update under a stable plan. Never expire a bucket before natural full refill.
5. The gateway forwards only after an allow decision. Redis failure yields 503 without an upstream attempt.

For example, an empty FREE bucket gains 0.4 tokens after 400 ms. A denied request at that point must preserve the 0.4 so another 600 ms suffices for one admission. Two simultaneous callers competing for that token can receive at most one allow decision.

## Security model

- Hash passwords with BCrypt. Verify JWTs on protected management endpoints. Enforce roles and ownership server-side, including individual key operations and analytics queries. Registration grants USER and FREE.
- Generate each API key from 256 bits of cryptographically secure randomness. Display the raw value once on creation. Persist only its SHA-256 digest and a non-secret display prefix alongside management metadata. Reject revoked keys.
- Strip gateway authentication credentials, including X-API-Key and Authorization, before forwarding. Never log passwords, API keys, authorization tokens or other credentials in any component.
- Restrict backend destinations to approved services to mitigate SSRF. Validate configured destinations and enforce the restriction when forwarding. Use HTTPS for public deployment and externalize secrets and configuration.

## API contracts

Paths use `{id}` for a resource ID. Public calls require no credentials. Owner and authenticated calls require a management JWT in `Authorization: Bearer <jwt>`. Owner operations are scoped to the caller, including key creation and listing. Admin calls additionally require ADMIN. Gateway calls require an active `X-API-Key`. Registration, login, GET users/me and GET admin/users have local implementations. Phase 4 implements the four keys operations, plan listing, administrative plan updates and user plan assignment. See the [current contracts](API_KEYS_AND_POLICIES.md#management-api). See [gateway contracts](GATEWAY.md) and [analytics contracts](ANALYTICS.md#dashboard-api) for current behavior. The [Phase 3 reference](CONTROL_PLANE_SECURITY.md#http-reference) defines current payloads, pagination and error behavior.

| Method | Path | Access | Success |
| --- | --- | --- | --- |
| POST | `/api/v1/auth/register` | Public | 201, new user on FREE |
| POST | `/api/v1/auth/login` | Public | 200, JWT |
| GET | `/api/v1/users/me` | Authenticated | 200, caller profile |
| POST | `/api/v1/keys` | Owner | 201, key shown once |
| GET | `/api/v1/keys` | Owner | 200, own key metadata |
| GET | `/api/v1/keys/{id}` | Owner | 200, key metadata |
| DELETE | `/api/v1/keys/{id}` | Owner | 204, soft revocation |
| GET | `/api/v1/plans` | Authenticated | 200, plan list |
| PATCH | `/api/v1/admin/plans/{id}` | Admin | 200, updated policy |
| PATCH | `/api/v1/admin/users/{id}/plan` | Admin | 200, updated assignment |
| GET | `/api/v1/admin/users` | Admin | 200, users |
| POST | `/api/v1/admin/routes` | Admin | 201, route |
| GET | `/api/v1/admin/routes` | Admin | 200, routes |
| GET | `/api/v1/admin/routes/{id}` | Admin | 200, route |
| PATCH | `/api/v1/admin/routes/{id}` | Admin | 200, updated route |
| DELETE | `/api/v1/admin/routes/{id}` | Admin | 204, route disabled |
| GET | `/api/v1/analytics/summary` | Owner | 200, own summary |
| GET | `/api/v1/analytics/usage` | Owner | 200, own usage |
| GET | `/api/v1/admin/analytics/summary` | Admin | 200, system summary |
| GET | `/api/v1/admin/analytics/usage` | Admin | 200, system usage |

| Gateway pattern | Access | Example forwarding |
| --- | --- | --- |
| `/gateway/products/**` | API key | `GET /gateway/products/7` → Product Service `GET /7` |
| `/gateway/orders/**` | API key | `GET /gateway/orders/9` → Order Service `GET /9` |

These examples assume enabled prefixes `/gateway/products` and `/gateway/orders`. Preserve the request method and remaining path. Return the upstream response when received.

### Example exchanges

All credential values are placeholders. These independent exchanges show selected headers and omit HTTP message framing.

```http
POST /api/v1/auth/login HTTP/1.1
Host: gateway.example.com
Content-Type: application/json

{"email":"alex@example.com","password":"<password>"}

HTTP/1.1 200 OK
Content-Type: application/json

{"accessToken":"<jwt>","tokenType":"Bearer","expiresIn":1800}
```

```http
POST /api/v1/keys HTTP/1.1
Host: gateway.example.com
Authorization: Bearer <jwt>
Content-Type: application/json

{"name":"demo"}

HTTP/1.1 201 Created
Cache-Control: no-store
Content-Type: application/json

{"id":17,"name":"demo","keyPrefix":"rlx_AAAAAAAA","createdAt":"2026-12-16T11:00:00Z","apiKey":"<one-time-key>"}
```

```http
PATCH /api/v1/admin/users/42/plan HTTP/1.1
Host: gateway.example.com
Authorization: Bearer <admin-jwt>
Content-Type: application/json

{"planId":2}

HTTP/1.1 200 OK
Content-Type: application/json

{"id":42,"name":"Ada","email":"ada@example.org","role":"USER","plan":"PRO","createdAt":"2026-12-16T10:00:00Z"}
```

```http
GET /gateway/products/7 HTTP/1.1
Host: gateway.example.com
X-API-Key: <active-key>

HTTP/1.1 200 OK
X-RateLimit-Limit: 10
X-RateLimit-Remaining: 9
X-RateLimit-Refill-Rate: 1
Content-Type: application/json

{"id":7}
```

```http
GET /gateway/orders/9 HTTP/1.1
Host: gateway.example.com
X-API-Key: <active-key>

HTTP/1.1 429 Too Many Requests
X-RateLimit-Limit: 10
X-RateLimit-Remaining: 0
X-RateLimit-Refill-Rate: 1
Retry-After: 1
Content-Type: application/json

{"error":"Rate limit exceeded"}
```

| Response header | Meaning |
| --- | --- |
| X-RateLimit-Limit | Bucket capacity |
| X-RateLimit-Remaining | Whole tokens available after the decision, rounded down |
| X-RateLimit-Refill-Rate | Tokens per second |
| Retry-After | On 429, seconds until another attempt, rounded up from the token deficit divided by refill rate. Other requests can consume the next token. |

| HTTP status | Meaning |
| --- | --- |
| 401 | Missing or invalid authentication, including a revoked key |
| 403 | Insufficient permissions |
| 404 | Missing resource or no matching enabled route |
| 429 | Rate limit exceeded |
| 502 | Upstream connection failure |
| 503 | Required dependency unavailable, including Redis |
| 504 | Upstream timeout |

## Analytics and operations

Try to enqueue only the request_logs fields without waiting for space. A background writer batches inserts into PostgreSQL. Expire records according to configurable retention, defaulting to 7 days. Exclude bodies, query strings and headers. A full queue, process termination or write failure can drop events. Dashboards may lag or undercount and must never determine quota. A failed analytics write alone must not cause a 503.

Use Actuator for health checks and metrics, including request latency, outcomes and dropped events. Keep operational logs structured and free of credentials.

## Verification strategy

| Level | Planned checks |
| --- | --- |
| JUnit unit | Normalization, permissions, prefix removal, full and empty buckets, fractional refill, long idle periods, capacity bounds and retry rounding. |
| Testcontainers integration | Apply Flyway to PostgreSQL, verify seeds and constraints, test JWT and key isolation, revocation, disabled routes, approved destinations and credential stripping against mocks. Exercise the Lua script with Redis. |
| Concurrency | Race multiple keys for one user's last token across replicas. Verify at most one admission before refill. With stable policy, admissions over elapsed time must never exceed the initial balance plus earned tokens. Check independent users and both routes. |
| Failure paths | Stop Redis and verify 503 with no forwarding. Simulate upstream connection failure and timeout, verify 502 and 504 and no refunds. Saturate the queue and fail batch writes while traffic continues. Verify retention and nullable log references. |
| End to end | Exercise both dashboard roles, owner isolation, plan changes and analytics against the Compose deployment. Run automated checks through GitHub Actions. |

### Benchmark plan

Use k6 against Docker Compose. Record hardware, network, replica count, plan mix, number of users and keys, payload sizes, mock latency, concurrency, warm-up, duration and offered load. Use enough independent users and refill capacity to sustain the admission workload. Measure excess-traffic rejection separately.

Compare direct mock and gateway paths under matched conditions. For admitted requests measure elapsed gateway processing time minus time awaiting the upstream on **each request**, then compute P95 across those samples. Report the measurement boundaries, direct baseline, achieved successful requests/s, status counts and errors. Keep rejected traffic out of successful throughput. Publish results against both targets even if missed.

## Open decisions and limitations

- Phase 7 resolves precision, time regression, overflow, plan reconciliation and TTL in the [distributed guide](DISTRIBUTED_LIMITING.md).
- Redis restart behavior depends on persisted data and expiry. One Redis instance offers no high availability. Losing state can recreate full buckets and quota preservation after data loss is not guaranteed.
- Route and key lookups use committed PostgreSQL data. Revision checks reject older policies while the bucket exists. In-flight lookups and Redis state loss remain boundaries.
- Analytics is best-effort. Performance targets remain unverified until Phase 10.

## Phase 9 client integration

The [React console](FRONTEND.md) consumes existing user and administrator APIs and sends bounded traffic through the authenticated gateway. The backend remains authoritative for identity, ownership, quotas and reporting. No backend schema or API changes were required.
