# Architecture decisions

These are selected designs for planned implementation. The [blueprint](ENGINEERING_BLUEPRINT.md) specifies behavior and open questions. The [roadmap](DEVELOPMENT_ROADMAP.md) identifies when to verify each choice.

## Application structure

| Decision and definition | Purpose and selected approach | Alternatives considered | Rationale | Trade-offs and limitations |
| --- | --- | --- | --- | --- |
| 01 · Modular monolith groups feature modules in one deployable unit. | Keep management and forwarding in one Spring Boot application. | Independently deployed microservices. | Local calls and a single build keep a small project easy to trace and run. | A release affects both planes. They share resources and failure exposure. |
| 02 · The Control Plane manages policy. The Data Plane applies it to live traffic. | Separate management and analytics APIs from per-request filtering and forwarding inside the application. | Mixed handlers or separate plane deployments. | Distinct responsibilities make authorization and the latency-sensitive path easier to review. | Logical separation provides no process isolation. Replicas must agree on configuration. |
| 03 · A gateway matches and proxies inbound HTTP requests. | Use Spring Cloud Gateway Server MVC with custom authentication and rate-limit filters. | Write proxy handling from scratch or rely on a built-in limiter. | Reuse routing infrastructure while retaining control over quota semantics. | Filter ordering, prefix handling, headers and timeout behavior require integration tests. |
| 04 · MVC uses servlet request handling. WebFlux supports reactive request pipelines. | Use MVC to integrate gateway filters with blocking JPA operations. | WebFlux with reactive data access or isolated blocking calls. | One programming model simplifies tracing and testing for a small team. | Slow I/O can occupy request threads. Benchmark under realistic upstream latency. |
| 05 · Package-by-feature groups code by business responsibility. | Keep each feature's API, logic and persistence together. | Global controller, service and repository packages. | Policy changes and their tests stay easy to locate. | Feature dependencies need discipline to prevent cycles and an oversized common package. |
| 06 · Horizontal scaling adds instances. Vertical scaling enlarges one host. | Begin with one gateway, then run identical instances behind Nginx. | Scale only the first host. | Multiple replicas expose distributed quota races and allow additional gateway capacity. | Shared stores can bottleneck. Load balancing adds a hop and deployment work. |

## State and traffic policy

| Decision and definition | Purpose and selected approach | Alternatives considered | Rationale | Trade-offs and limitations |
| --- | --- | --- | --- | --- |
| 07 · PostgreSQL stores relational records. Redis holds shared bucket state. | Keep users, plans, keys, routes and request logs in PostgreSQL. Update balances in Redis. | PostgreSQL row locking for every admission or Redis for all records. | Relational constraints support ownership and reporting. Redis supports short atomic updates across gateways. | Two services require operation and testing. Policy edits and bucket updates have no shared transaction. |
| 08 · Token Bucket accumulates credit up to a cap and spends it per admission. | Use refill rate for sustained traffic and capacity for bursts. | Fixed Window counts per interval, Sliding Window counts recent requests, Leaky Bucket drains at a controlled rate. | Two plan values express burst and sustained limits. Fixed windows permit boundary spikes, exact sliding logs retain more history and queued leaky buckets introduce waiting. | Bursts can reach upstreams immediately. Precision and elapsed-time rules affect fairness. |
| 09 · A quota identity determines which requests compete for credit. | Key buckets by user ID across keys, routes and replicas. | Separate buckets per API key. | Issuing extra credentials cannot multiply a subscription allowance. | One busy client can exhaust another client's allowance under the same account. |
| 10 · Lazy refill calculates earned credit on demand. | Compute elapsed time from Redis time whenever a request arrives. | Scheduled refill of every bucket. | Idle users require no timer work. A safe TTL reclaims idle state. | Each decision needs time arithmetic. Early expiry or discarded fractions can distort credit. |
| 11 · Atomicity prevents other decisions from interleaving with a bucket update. | Execute refill, check, consumption, state write and expiry in one Redis Lua invocation. | Separate reads and writes or optimistic transactions with retries. | Two replicas cannot both spend the same last token. One invocation avoids retry loops under contention. | Scripts occupy Redis during execution and must stay short. Atomic execution provides no durability guarantee after data loss. |
| 12 · Fail closed denies admission when enforcement is unavailable. | Return 503 when Redis cannot supply a decision. Reserve 429 for known exhaustion. | Fail open and continue proxying. | Avoid unmetered traffic during an outage and distinguish infrastructure failure from quota denial. | A Redis outage also stops legitimate requests. A single Redis instance lacks high availability. |

## Credentials, identifiers and analytics

| Decision and definition | Purpose and selected approach | Alternatives considered | Rationale | Trade-offs and limitations |
| --- | --- | --- | --- | --- |
| 13 · SHA-256 is a deterministic digest. BCrypt is a cost-adjustable password hash. | Hash uniformly random 256-bit API keys with SHA-256 for indexed lookup. Use BCrypt for human passwords. | BCrypt verification on each API request. | High-entropy generated secrets allow fast digest lookup. Passwords need expensive guessing resistance. | Security depends on strong randomness and secret handling. A lost raw key requires replacement. |
| 14 · BIGINT is a 64-bit integer. UUID is a 128-bit identifier. | Use PostgreSQL-generated BIGINT primary keys for all five tables. | Application-generated UUIDs. | A shared database already coordinates inserts. Compact keys simplify joins and readable examples. | Sequential IDs are predictable and require ownership checks. Independent ID generation is harder. |
| 15 · Asynchronous logging separates request completion from persistent writes. | Offer metadata to a bounded queue and batch PostgreSQL inserts in the background. | Synchronous per-request inserts or an unbounded queue. | Bound memory and keep analytics write latency off the request path. | Reports can lag. Saturation, crashes and storage failures may drop events. Counts cannot serve as the quota authority. |

## Phase 2 implementation decisions

| Decision | Approach and rationale | Alternatives and trade-offs |
| --- | --- | --- |
| 16 · Runtime configuration | Inject environment variables into Boot and interpolate Compose settings from the same local values. This avoids bundling secrets in the JAR. | Hardcoded values couple builds to machines. Local files need private permissions and explicit JVM loading. |
| 17 · Schema ownership | Flyway provides ordered, auditable SQL changes. Hibernate validates entity mappings at startup. | Hibernate update is convenient for prototypes but leaves schema evolution implicit. Versioned SQL needs review and forward fixes. |
| 18 · Infrastructure tests | Use disposable PostgreSQL and Redis containers to check actual protocols and migrations. | Mocks are faster for isolated logic. Shared development services would couple tests to persistent data. Containers require Docker and image downloads. |

### How the foundation fits together

| Concept | RateLimitX example and trade-off |
| --- | --- |
| Spring Boot | Auto-configuration and an embedded server turn the application into an executable JAR. This reduces manual servlet configuration, but classpath changes can alter defaults. Check the dependency tree and startup tests. |
| Spring Cloud | A family of distributed application libraries. Gateway Server MVC supplies the HTTP proxy framework. A custom proxy would give more control but require maintaining HTTP handling. |
| Release train and Maven BOM | A release train groups compatible Spring Cloud projects. A bill of materials is a Maven POM listing managed versions. Importing Cloud 2026.0.0 selects Gateway 5.1.0 when declared. It adds no gateway by itself. Independent version pins require separate compatibility checks. |
| Maven Wrapper | Project scripts select Maven 3.10.2 on developer machines and CI. A global Maven install can drift. The first wrapper run needs a download or a populated cache. |
| Docker Compose and networking | Compose describes services, storage and network wiring in one file. Its bridge provides service discovery and isolation from other projects. Host port mapping lets the macOS JVM connect without joining the bridge. Native installations would require separate setup and cleanup. |
| Images, containers and volumes | An image packages software, a container runs that image and a volume stores durable files. PostgreSQL uses a named volume so container replacement retains data. Persistent state also retains old initialization settings. Testcontainers uses disposable instances for repeatability. |
| Health checks and Actuator | A health check probes current readiness. Compose checks each server directly. Actuator supplies application-level diagnostics, including connectivity through the configured clients. A running process alone cannot confirm either connection. Anonymous users receive only aggregate health and group names. |
| Redis persistence and memory | The append-only file records writes for replay. Synchronizing every second trades a possible loss window for lower write overhead than syncing every write. The noeviction policy avoids silently dropping buckets, but writes can fail at a memory ceiling. See the [local limits](DEVELOPMENT_ROADMAP.md#access-and-durability). |
| Environment variables and secret management | Environment variables are named process inputs. Externalizing values such as the JDBC port lets one JAR run in several environments. A private local file is simple but lacks managed secret rotation. Keep it out of Git and avoid printing expanded configuration. |
| Connection pooling | HikariCP lends reusable JDBC connections instead of opening one per query. A bounded pool protects PostgreSQL but can make callers wait when all connections are busy. |
| JUnit and Testcontainers | JUnit discovers tests and checks outcomes. Testcontainers manages real dependencies for those tests. A direct SQL query verifies the driver, while an HTTP health assertion verifies the application path. Container startup costs more than a mock. |
| Git and GitHub Actions | Git records versioned snapshots locally. GitHub Actions automates checks on repository events. Running the same Wrapper command on main pushes and pull requests reduces manual omissions, but local success cannot verify hosted runner access or behavior. |

## Phase 3 Control Plane decisions

The [security guide](CONTROL_PLANE_SECURITY.md) includes executable setup instructions, request flows and interview questions. These decisions extend the existing monolith. Gateway authentication remains deferred.

| Decision | Selected mechanism and purpose | Alternative and trade-off |
| --- | --- | --- |
| 19 · Authentication | Spring Security's DAO provider checks BCrypt at cost 12. Registration rejects passwords exceeding 72 UTF-8 bytes. | Argon2id is memory-hard. BCrypt follows the agreed design with CPU cost and an input limit. Fast SHA-256 alone is unsuitable for human passwords. |
| 20 · Token trust | Nimbus signs and validates HS256 using a private environment key. Pin algorithm and issuer, require timestamps, role and a positive ID. Default lifetime is 30 minutes. | Sessions support immediate central invalidation. Stateless JWTs avoid shared login state but retain stale role claims. RS256 separates signing and verification privileges at higher key-management cost. |
| 21 · Authorization | Restrict methods and paths in the MVC filter chain. Map a signed role to a Spring authority. Derive profile identity from the subject. | Per-controller checks alone risk omissions. Role checks still need ownership rules. No refresh flow, automatic role refresh or token blacklist exists. |
| 22 · Atomic account creation | Use one transactional insert with server-assigned role and FREE plan. A targeted PostgreSQL conflict result drives 409. | A preliminary lookup cannot guarantee uniqueness under concurrency. Native SQL is database-specific but keeps unrelated constraint failures distinct. |
| 23 · Administrative trust | Provision only on explicit startup opt-in, before serving HTTP. The unique email constraint arbitrates concurrent instances. Never update an existing row. | Public admin registration would violate the trust boundary. Manual SQL bypasses application validation. Bootstrap requires private, short-lived operator configuration. |
| 24 · HTTP boundary | Use validated input records, safe profile projections, an entity graph for plan loading and shared ProblemDetail responses in MVC and security handlers. | Serializing entities couples the schema to the API and risks hash disclosure. DTO mapping and explicit error handling add maintenance but constrain the contract. |

### Verification of the Phase 3 boundary

The same bearer challenge now covers MVC login failures and filter-level 401 responses. Spring Security still calculates permissions before invoking controllers. A transaction selects FREE during the insert, so callers cannot supply plan IDs. The admin listing fetches each page with its to-one plan association. This avoids per-row lookups at the cost of a join and a possible count query.

**Interview question — Why verify the exposed Actuator endpoint inventory as well as anonymous responses?** An endpoint can be registered yet hidden by a 401 response. Checking the inventory confirms that only health and info are registered for web use. Permission tests separately verify the access policy.
