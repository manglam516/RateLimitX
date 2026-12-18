# Phase 5 — API gateway and request routing

Verified locally with Java 21. See [Actions](https://github.com/manglam516/RateLimitX/actions) for commit-specific hosted results. This is a routing gateway with authentication. At Phase 5 it consumed no tokens. [Phase 6](TOKEN_BUCKET.md) introduced local quotas, [Phase 7](DISTRIBUTED_LIMITING.md) replaced the runtime with Redis and [Phase 8](ANALYTICS.md) observes gateway completion.

## Run the demo

Follow the [Java 21 and Compose setup](../README.md#local-development) and [administrator provisioning instructions](CONTROL_PLANE_SECURITY.md#setup-and-operation). Keep the local database password and JWT secret. Merge these non-secret settings into an existing private environment file and reload the application process.

```dotenv
PRODUCT_PORT=18081
ORDER_PORT=18082
GATEWAY_ORIGINS=http://127.0.0.1:18081,http://127.0.0.1:18082
GATEWAY_CONNECT_MS=2000
GATEWAY_RESPONSE_MS=5000
```

Compose substitutes published ports. The Java process reads the exported environment. If a host port changes, adjust the corresponding origin and administrator route too. Empty origins fail closed. Changes to operator settings require restart. Committed database route edits take effect on subsequent lookups.

```sh
docker compose config -q
docker compose up -d --wait
docker compose ps
curl -fsS http://127.0.0.1:18081/health
curl -fsS http://127.0.0.1:18082/health
```

Both mock containers use the same [Node built-in HTTP server](../mocks/server.mjs) and pinned node:24.13.0-alpine image. Each has a distinct service label, read-only filesystem, non-root process, 64 connection ceiling, 1 MiB body cap and HTTP health probe. These local fixtures have no database or credential diagnostics. Keep their loopback ports private. Use `docker compose stop` to retain volumes.

```mermaid
flowchart LR
    Java[Host JVM] -->|127.0.0.1 port 18081| P[product-service port 8080]
    Java -->|127.0.0.1 port 18082| O[order-service port 8080]
    Future[Future container JVM] -. Compose DNS .-> P
    Future -. Compose DNS .-> O
```

**Why does localhost break when Java moves into Compose?** Loopback then points at the application container. Compose provides name resolution on its isolated project network. Use `http://product-service:8080,http://order-service:8080` for origins and change both stored destinations. Service names survive IP changes. Fixed IPs are brittle and a separate discovery server adds no value here. Containerized Java remains a deployment option.

## API examples

Use a private shell with tracing disabled and substitute a short-lived admin JWT and a separately issued [API key](API_KEYS_AND_POLICIES.md). Never paste credentials into issues, command history or URLs. These sample placeholders cannot authenticate. Use HTTPS outside local development.

```sh
BASE=http://127.0.0.1:8080
ADMIN_JWT='<admin-jwt>'
KEY='<issued-api-key>'
ROUTES="$BASE/api/v1/admin/routes"
admin() { curl -sS -H "Authorization: Bearer $ADMIN_JWT" -H 'Content-Type: application/json' "$@"; }
admin -d '{"name":"Products","pathPrefix":"/gateway/products/","targetUrl":"http://127.0.0.1:18081"}' "$ROUTES"
admin -d '{"name":"Orders","pathPrefix":"/gateway/orders","targetUrl":"http://127.0.0.1:18082","enabled":true}' "$ROUTES"
admin "$ROUTES?page=0&size=20"
ID=1 # substitute the returned Products id
admin "$ROUTES/$ID"
admin -X PATCH -d '{"name":"Product demo"}' "$ROUTES/$ID"
curl -sS -H "X-API-Key: $KEY" "$BASE/gateway/products/123?currency=INR"
curl -sS -H "X-API-Key: $KEY" -H 'Content-Type: application/json' -d '{"quantity":2}' "$BASE/gateway/orders/echo"
admin -X DELETE "$ROUTES/$ID"
admin -X PATCH -d '{"enabled":true}' "$ROUTES/$ID"
```

Example creation response, HTTP 201, followed by the product GET and order POST bodies, both HTTP 200.

```json
{"id":1,"name":"Products","pathPrefix":"/gateway/products","targetUrl":"http://127.0.0.1:18081","enabled":true,"createdAt":"2026-12-16T12:00:00Z","updatedAt":"2026-12-16T12:00:00Z"}
```

```json
{"service":"product","method":"GET","path":"/123","query":"currency=INR"}
```

```json
{"quantity":2}
```

| Method under /api/v1/admin/routes | Contract |
| --- | --- |
| POST | 201 with the new representation. Name is trimmed, nonblank, control-free and at most 100 characters. Prefix and target are required strings. Enabled defaults to true. |
| GET | 200 with items, page, size and totalElements. Both states appear in ascending ID order. Page starts at zero. Size defaults to 20 and permits 1–100. |
| GET /{id} | 200 with the route or 404. |
| PATCH /{id} | 200 with the updated representation. Supply one or more creation fields. Omitted fields survive. Null, unknown fields and empty objects fail. Re-enable explicitly with enabled true. |
| DELETE /{id} | 204 without a body, including repeats. Missing IDs return 404. |

All five operations require ADMIN. Missing or invalid authentication returns 401, insufficient role 403, invalid input 400 and prefix conflicts 409. V5 has an identity primary key and unique prefix index. No separate redundant prefix index or request logs. A disabled record reserves its prefix and preserves its identity for historical analytics. Row locks serialize changes. A unique constraint handles simultaneous creates even when neither transaction has seen a row.

```mermaid
flowchart LR
    Admin --> JWT --> Role{ADMIN}
    Role -->|No| Deny[403]
    Role -->|Yes| Validate[Validate edits]
    Validate --> Transaction[Insert or lock and update]
    Transaction --> Commit[Commit in PostgreSQL]
    Transaction --> Conflict[Duplicate prefix 409]
```

```mermaid
erDiagram
    PLANS ||--o{ USERS : defines
    USERS ||--o{ API_KEYS : owns
    PLANS {
        bigint id PK
        int refill_rate
        int burst_capacity
    }
    USERS {
        bigint id PK
        bigint plan_id FK
        varchar email UK
    }
    API_KEYS {
        bigint id PK
        bigint user_id FK
        varchar key_hash UK
        timestamptz revoked_at
    }
    ROUTES {
        bigint id PK
        varchar name
        varchar path_prefix UK
        varchar target_url
        boolean enabled
        timestamptz created_at
        timestamptz updated_at
    }
```

Routes are global configuration. There is no route-to-user association. The first three tables show selected fields only.

## Architecture and request flow

An API gateway centralizes request admission and destination selection. As a reverse proxy, it receives a downstream client's request and makes a separate upstream request on the client's behalf. Product and Order never need to understand the gateway key format.

```mermaid
flowchart LR
    Operator --> Management[Management MVC controllers]
    Management --> DB[(PostgreSQL)]
    Client --> Gateway[Gateway MVC]
    Gateway --> DB
    Gateway --> Product
    Gateway --> Order
```

| Interview question | Answer and trade-off |
| --- | --- |
| Why a reverse proxy instead of a forward proxy? | A forward proxy serves clients choosing external destinations. Here operators choose origins and clients select a public path. That limits outbound authority but centralizes availability risk. |
| Would a load balancer replace this? | A load balancer spreads work among replicas. This gateway selects services and identifies key owners. A future balancer can distribute traffic among identical gateways. |
| Why no service mesh? | A mesh applies network policies between services through a separate traffic layer. Two mocks and one application need ingress authorization without sidecars or another control system. |
| Why Spring Cloud Gateway Server MVC? | Its functional routes and proxy exchange reuse servlet security and blocking JPA. WebFlux can multiplex nonblocking I/O but blocking database access would need isolation. MVC workers stay occupied during slow calls. |
| What is a filter? | A filter wraps dispatch and may stop a request. The servlet filter authenticates before MVC. The functional handler then creates a sanitized Gateway exchange. One boundary avoids repeating checks in every route. |

### Plane selection and authentication

```mermaid
flowchart TD
    Request --> Match{Gateway path}
    Match -->|Yes| First[First chain requires GATEWAY authority]
    Match -->|No| Second[Management chain]
    Second --> JWT[JWT and role rules]
    Second --> Public[Registration login and health exceptions]
    Second --> Default[Deny unmatched paths]
```

Spring Security chooses the first matching chain. The ordered gateway chain installs [GatewayAuthenticationFilter](../src/main/java/com/ratelimitx/gateway/GatewayAuthenticationFilter.java) before anonymous authentication. It accepts one X-API-Key, ignores bearer credentials and uses no session or browser cookie authentication. This permits CSRF protection to be disabled within this chain. CORS is not opened. The fallback management chain still validates JWTs and owns the minimal health exception.

```mermaid
flowchart LR
    Route[Enabled match] --> Single{One valid key}
    Single -->|No| Fail[401]
    Single -->|Yes| Digest[SHA-256 lookup]
    Digest --> Active{Active record}
    Active -->|No| Fail
    Active -->|Yes| Principal[Route and key identity with user policy]
```

**Where does the authenticated policy live?** An immutable Context principal in the servlet SecurityContext holds a RouteView and ApiKeyIdentity. Its nested policy carries user ID, plan ID, refill rate and capacity. Spring clears request authentication after dispatch. Unlike a singleton field, this does not mix users. Neither raw key nor digest goes into the principal. A new request reads current committed policy. A concurrent revocation cannot recall bytes already sent.

### Dynamic route matching

[RouteRepository](../src/main/java/com/ratelimitx/route/RouteRepository.java) filters enabled rows by exact equality or a prefix followed by a slash at position one. Ordering by descending prefix length and selecting one gives deterministic results because canonical prefixes are unique. A prefix contains one or more ASCII letter, digit, underscore or hyphen segments below /gateway, up to 255 characters in total. One final slash is removed. Matching is case-sensitive. No wildcard, root, dot segment, query or fragment is legal in configuration.

```mermaid
flowchart LR
    Path --> Safe{Safe raw path}
    Safe -->|No| Reject[400]
    Safe -->|Yes| SQL[Enabled whole segment candidates]
    SQL --> Found{Any match}
    Found -->|No| Missing[404]
    Found -->|Yes| Longest[Longest prefix]
```

```mermaid
flowchart TD
    P["/gateway/products/special/7"] --> Child{Special enabled}
    Child -->|Yes| A["Child receives /7"]
    Child -->|No| Parent{Products enabled}
    Parent -->|Yes| B["Parent receives /special/7"]
    Parent -->|No| C[404]
```

**Does disabling a child deny access to that path?** No. The enabled parent can still match. Disabling is not a deny rule. To retire an entire path review all overlapping routes. The products prefix never matches productsXYZ. Unknown routes return 404 before key validation. This discloses whether a path matches, without returning configuration. The servlet container or firewall can reject malformed traffic earlier.

**Why query every time?** Static Java definitions require redeployment. An in-memory trie makes reads faster but replicas can disagree after disabling a route. PostgreSQL provides shared committed data without invalidation infrastructure. Each successful request pays for a route query and a separate indexed identity query. These are separate snapshots. Throughput remains unmeasured.

## Forwarding and transport

[GatewayConfiguration](../src/main/java/com/ratelimitx/gateway/GatewayConfiguration.java) registers one GatewayRouterFunctions route. It builds a ProxyExchange request and delegates to Gateway MVC 5.1.0 RestClientProxyExchange. The framework streams bodies and supplies a response callback. The higher-level ProxyExchangeHandlerFunction rebuilds parameters from parsed values. Using the exchange directly preserves raw query ordering, plus signs and percent escapes without implementing a second proxy.

```mermaid
flowchart TD
    Client --> Firewall --> Match[Resolve route] --> Auth[Authenticate key and policy]
    Auth --> Bound[Check method body and destination]
    Bound --> Rewrite --> Clean[Select request headers]
    Clean --> Exchange[Gateway MVC exchange]
    Exchange --> Backend
    Backend --> Response[Select response headers and stream bytes]
    Response --> Client
```

```mermaid
flowchart LR
    Public["/gateway/products/123?currency=INR"] --> Strip["Strip /gateway/products"]
    Strip --> Path["/123"]
    Path --> Target["Approved origin plus /123?currency=INR"]
```

**Why rewrite instead of redirect?** A rewrite changes only the upstream URI. A redirect tells the caller to make another request and can disclose an internal origin. Only the matched prefix is stripped. An empty tail becomes /. The raw path permits ASCII unreserved characters, slashes and encoded spaces (%20). Repeated slashes, double dots, dot segments, backslashes, other escapes and double encoding are rejected conservatively. This excludes some legitimate Unicode paths. The URI builder replaces only the path on the approved origin. A raw query is added after the query delimiter without decoding or accepting a new authority. Do not put secrets in query parameters.

GET, POST, PUT, PATCH, DELETE and HEAD are supported. Send JSON or binary data with a known length. The application rejects declared bodies above 1 MiB (413), Transfer-Encoding uploads (411), multipart and form content (415). Container limits can reject a request earlier. Unknown-length streaming, upgrades and WebSockets are outside this contract. No application-level response buffer or response size limit is added. Only send traffic to trusted finite-response services. The mocks use /echo for JSON and binary POST, PUT or PATCH. Other paths report method, service, path and query, never request headers. Use /error/404, /error/500 and /delay for controlled failures.

### Header trust boundary

```mermaid
flowchart LR
    Incoming --> Allowed[Request allowlist]
    Allowed --> Remove[Subtract Connection tokens]
    Remove --> Client[HTTP client generates Host and framing]
    Client --> Upstream
    Upstream --> Select[Response allowlist minus Connection tokens]
    Select --> Caller
```

| Direction | Allowed fields | Why |
| --- | --- | --- |
| Request | Accept, Accept-Language, Accept-Encoding, Content-Type, Content-Encoding, If-None-Match, If-Modified-Since, Range | Keep representation and conditional semantics. The HTTP client derives authority and framing. |
| Response | Content-Type, Content-Encoding, Content-Language, ETag, Last-Modified, Content-Range, Accept-Ranges, Vary, Retry-After | Preserve representation bytes and validators. Disable automatic decompression. No upstream cookies, Location, Server or authentication challenges are copied. |

**Why remove Connection tokens even from an allowlist?** End-to-end fields describe the representation or operation. Hop-by-hop fields apply to one transport leg. A sender can nominate additional fields in Connection. Even an allowed field nominated there must be removed. Connection, Keep-Alive, Upgrade, Transfer-Encoding and manually supplied Content-Length never cross as trusted framing.

**Can an upstream rely on X-Forwarded-For?** This gateway strips client-provided Forwarded, X-Forwarded-*, user identity, Cookie, Authorization, Proxy-Authorization and X-API-Key. None prove caller identity to the upstream. A trusted proxy could regenerate metadata in a later contract. Explicit allowlists can break custom headers and interactive redirects. Review contracts before extending them. Upstream bodies are opaque and can disclose whatever an approved application writes. Never log credentials, bodies or complete access URLs.

### Destination security

Server-side request forgery (SSRF) occurs when input causes a server to contact an unintended destination. An administrator can select only exact HTTP or HTTPS origins provisioned by the operator. A blocklist alone misses new internal services.

```mermaid
flowchart TD
    URL --> Parse[Parse scheme host explicit port]
    Parse --> Allow{Exact approved origin}
    Allow -->|No| Reject[Reject configuration or fail closed]
    Allow -->|Yes| DNS[Check resolved addresses]
    DNS --> Safe{Address policy passes}
    Safe -->|No| Reject
    Safe -->|Yes| Connect[Recheck at connection and never follow redirects]
```

[Origins](../src/main/java/com/ratelimitx/route/Origins.java) accepts explicit ports 1–65535 and ASCII hosts. No user info, path, trailing slash, query or fragment is permitted. Literal IPv6 origins are outside this configuration grammar. An empty list permits no destination. Keep operator settings trusted. Route writes validate current resolution. Forwarding repeats validation, including after an operator removes an origin. An unavailable or disallowed stored destination fails with 502. DELETE can still disable it.

**Why check DNS twice?** A name can change between validation and connection (DNS rebinding). The Apache connection manager also validates the address set it will use. Link-local, unspecified, multicast and known metadata destinations are denied. Only explicitly approved single-label service names or numeric hosts can point to local/private addresses. This accommodates Compose names and local mocks. DNS changes to other permitted addresses, pooled connections, operator mistakes and unusual network ranges remain risks. Restrict egress and use trusted DNS and TLS in deployment. Never approve arbitrary internal services or the gateway itself.

### Timeouts and errors

```mermaid
flowchart TD
    Request --> Match{Route available}
    Match -->|No| Missing[404]
    Match -->|Yes| Key{Key valid}
    Key -->|No| Unauthorized[401]
    Key -->|Yes| Attempt[One exchange]
    Attempt --> Refused[Transport or invalid response 502]
    Attempt --> Timeout[Timeout 504]
    Attempt --> Reply[Preserve upstream status and bytes]
```

| Interview question | RateLimitX behavior |
| --- | --- |
| What do the timers cover? | GATEWAY_CONNECT_MS defaults to 2000 for pool acquisition and connection establishment separately. GATEWAY_RESPONSE_MS defaults to 5000 for socket and response waits. Both accept 1–60000 ms. Blocking waits occupy MVC workers. |
| Is five seconds an overall deadline? | No. DNS, multiple addresses, TLS negotiation, writes and incremental response reads can extend elapsed time. Failures after response commitment can terminate a transfer without replacing its status. |
| Why preserve 500? | A valid upstream 500 is an application response. A refused connection or invalid upstream exchange before commitment produces 502. A detected socket or pool wait timeout produces 504. Gateway-generated failures omit destinations and exception details. |
| Why avoid retries? | A delayed POST might already have created an order. A second attempt could duplicate the side effect. Retries need an explicit idempotency contract. Redirect following is also disabled. A 302 retains its status without Location. |

Example gateway failure, HTTP 504 with application/problem+json. An instance path can also appear.

```json
{"type":"about:blank","title":"Gateway Timeout","status":504,"detail":"Gateway Timeout"}
```

Current runtime guidance is in [Phase 7 distributed limiting](DISTRIBUTED_LIMITING.md).

## Future integration as designed in Phase 5

```mermaid
flowchart LR
    Context[Authenticated user policy] --> Exchange[Forward today]
    Context -. Future .-> Bucket[Token Bucket decision]
    Bucket -.-> Redis[Atomic Redis operation]
    Redis -. Allowed .-> Exchange
    Redis -. Excess .-> Reject[429]
    Redis -. Unavailable .-> Closed[503]
    Exchange -. Future .-> Analytics[Metadata only]
```

**Where should quota evaluation occur?** After authentication and before exchange, using context.identity().policy(). The future key is `ratelimit:user:{userId}`. Key IDs would multiply the user's quota. The dotted paths are design only. Phase 5 shipped without enforcement. Phase 6 implements local admission and 429. Phase 7 adds Redis, Lua and fail-closed 503. Phase 8 records metadata on completion including early failures. Performance targets remain unverified.

## Regression record

- The default shell selected Java 25. Explicit JAVA_HOME and PATH selected Temurin 21 for the Wrapper, compilation and packaged smoke test.
- A double-encoded path produced 401 during early rejection. The firewall rejected before the gateway filter and the fallback error dispatch obscured the cause. A RequestRejectedHandler now emits generic 400 directly. Integration tests check the status and unchanged upstream hit counter.
- A first mock design assumed Content-Length. Spring can stream the outgoing body using chunked framing even with a known incoming length. Node handles framing in its built-in parser. Direct chunked and through-gateway JSON checks passed. Never copy client framing to work around a backend.
- The ordinary MVC proxy handler rebuilds query parameters. The exchange-level implementation preserved repeated query names, literal plus, encoded plus and encoded spaces in real HTTP tests.
- The [gateway integration tests](../src/test/java/com/ratelimitx/GatewayTests.java) use random local HTTP ports and Testcontainers. Only test servers inspect credential absence. [Boundary tests](../src/test/java/com/ratelimitx/gateway/GatewayBoundaryTests.java) exercise Connection nominations, URI approval and raw paths. Rerun with `./mvnw clean verify`. Separate packaged smoke tests used disposable PostgreSQL and Redis with both real Compose mocks.

Maven reported HTTP 401 for optional prefix metadata from Flyway community support and MavenFeed. Those feeds declined the metadata requests. Dependency resolution, compilation, tests, packaging and the offline dependency tree succeeded without adding credentials. The warnings remain. Dependency resolution from a completely empty Maven cache was not verified.

## Final review notes

**Why test with a socket in addition to an HTTP library?** Java's HTTP client normally restricts Host and Connection. A loopback socket test sends an alternate Host and nominates If-None-Match in Connection. The isolated server checks its own authority, absence of that conditional field, PATCH, Accept and Content-Type. Production mocks never echo credentials.

The first socket check saw `application/json;charset=UTF-8` for an incoming `application/json`. The MVC header view inferred a charset while the body bytes remained unchanged. The gateway now reads allowed header values directly from the servlet, then removes Connection nominations. The test checks the exact declaration. This matters when intermediaries preserve bytes and downstream decoders rely on the declared encoding.

**Why normalize timestamps?** Java Instants can carry nanoseconds. PostgreSQL timestamps store microseconds. Creating an object and then reading it could display different fractions. Route writes now truncate instants to microseconds. Concurrent PATCH tests compare creation time, independent field edits, ordered listing and repeated disable results.

**Can a route bypass validation after insertion?** The isolated test changes a stored destination through JDBC and expects 502 on dispatch. Admin creation and updates also reject disallowed origins. This test covers configuration drift. DNS and infrastructure risks remain. Timeouts use a 1.5 second read setting against a four-second test delay. A hit counter verifies one POST without a second attempt. The Compose exercise uses the normal five-second response setting.

Phase 6 now evaluates a per-user Token Bucket at the authenticated policy boundary. Phase 7 combines refill, admission and consumption in one Redis Lua operation across instances. The Phase 5 results above predate the local quota tests.
