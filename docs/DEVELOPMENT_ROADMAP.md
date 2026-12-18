# Development roadmap

Phase 1 documentation is complete. Phase 2 established the local environment. Phase 3 is complete at the 20% milestone. Phase 4 passed local verification at the 30% milestone. Phase 5 passed local verification at the 40% milestone. Remote CI is tracked separately in [Actions](https://github.com/manglam516/RateLimitX/actions). Percentages estimate cumulative project completion. The [blueprint](ENGINEERING_BLUEPRINT.md) defines the contracts and the [decision records](ARCHITECTURE_DECISIONS.md) explain the choices.

## Working agreement

Use two prompts for **each implementation step** within a phase.

1. Implement the scoped change.
2. Test and verify the change, update documentation and create a Git commit.

Phase 1 is documentation only. The Phase 2 foundation is the first local commit. Add tests alongside implementation throughout the project. Phase 10 brings the parts together.

## Phase gates

| Phase and cumulative estimate | Objective | Deliverables | Completion criteria |
| --- | --- | --- | --- |
| 1 · Requirements and engineering blueprint · 5% | Establish scope and design. | README, engineering blueprint, roadmap and architecture decisions. | FR01–FR13, diagrams, contracts, risks and acceptance criteria are documented. Targets are identified as unverified. |
| 2 · Project initialization and environment setup · 10% | Establish a reproducible development environment. | Compatibility-verified versions, Java 21 Maven project with a base package for future features, Compose dependencies, Flyway setup, Actuator and GitHub Actions baseline. | A clean setup builds, starts one application with PostgreSQL and Redis, reports health and passes the CI build command locally. Track the first hosted CI run separately. |
| 3 · User authentication and authorization · 20% | Protect management operations. | User and plan migrations, Flyway plan seeds, registration, login, profile, BCrypt, JWT and role checks. | Registration assigns USER and FREE. Normalized duplicate emails are rejected. Valid JWTs retrieve the caller profile. Invalid credentials and forbidden operations yield 401 and 403 respectively. |
| 4 · API key, subscription plan and policy management · 30% | Bind client credentials to user policy. | Key migration and owner operations, plan listing, admin user listing, policy updates and plan assignment. | Multiple keys resolve to one owner. Raw keys appear only at creation. Revoked keys fail validation. Ownership and admin restrictions pass tests. |
| 5 · API gateway and request routing · 40% | Proxy authenticated requests through one gateway. | Route migration, admin route APIs, MVC filters and Product and Order mocks. | Both prefixes route correctly after stripping. Disabled routes yield 404. Invalid keys fail. Credentials stay out of upstream requests. Destination checks and 502/504 handling pass. |
| 6 · Token Bucket rate-limiting engine · 55% | Define and verify bucket arithmetic. | Custom decision logic, precision and time rules, response headers and immediate rejection behavior. | Deterministic tests cover bursts, partial refill, bounds, one-token cost, 429 retry timing and no refunds on upstream failure. |
| 7 · Distributed rate limiting, Redis and Lua atomicity · 70% | Enforce one quota across replicas. | Redis hash and TTL, atomic Lua decision, multiple gateways addressed directly (Nginx deferred), documented plan-change, synchronization and restart behavior. | Concurrent multi-key requests across instances respect the shared quota. Independent users remain isolated. Expiry cannot grant early credit. Redis outage yields 503 without forwarding. |
| 8 · Request logging and usage analytics · 80% | Collect usage without blocking requests. | Request log migration, bounded queue, batch persistence, configurable retention, structured logs, metrics and four analytics APIs. | Healthy writes produce expected summaries. Tests verify scope, metadata privacy, 7-day default retention and continued traffic under queue saturation and writer failure. |
| 9 · Frontend dashboard · 90% | Expose management and usage flows. | React and TypeScript user and admin dashboards. | Users manage their keys and view their usage. Administrators manage plans, assignments and routes and inspect system usage. API permissions hold independently of UI controls. |
| 10 · Integration testing, benchmarking and deployment · 100% | Verify the full deployment and report performance. | Compose deployment instructions, integrated CI checks, failure and concurrency results, reproducible k6 workload and benchmark report. | Reproduce the stack from a clean environment, verify health and end-to-end flows, pass correctness checks and compare measured throughput and P95 overhead with both targets. Record any shortfall explicitly. |

## Phase 4 — API keys, plans and policies

**Phase 4 passed local verification.** See [API contracts, diagrams and interview questions](API_KEYS_AND_POLICIES.md) and [architecture decisions](ARCHITECTURE_DECISIONS.md#phase-4-keys-and-policies).

- V4 added only api_keys to the existing V1–V3 database. Fresh PostgreSQL Testcontainers and the development upgrade passed Hibernate validation. Local startup returned health UP and both key and plan listing denied anonymous access. No development keys were created.
- The local Java 21 Wrapper suite passed 38 tests (7 unit and 31 integration), with no failures, errors or skips. It includes the Phase 2 and 3 coverage, key format and digest tests, real JWT and database checks, concurrent DELETE and PATCH requests and policy resolution after reassignment.
- A packaged Phase 3 application and its Phase 4 successor ran against the same disposable database. V4 preserved the previous account and its JWT continued to work through plan reassignment. Phase 5 gateway integration, balance adjustment, Redis caching, Lua and enforcement are outside these results.

| Problem | Root cause | Correction and lesson |
| --- | --- | --- |
| A numeric label returned 201 instead of 400. | JSON binding coerced a number into a string before validation. | Require a JSON string before stripping and checking the name. A regression test asserts 400 and verifies no key was saved. Validate wire types before coercion. |
| The prior default-deny test expected plan listing to be forbidden. | The previous phase had no plan API. | Assert authenticated listing works and retain a denial assertion on future route management. Keep negative tests on paths that remain closed. |
| Revocation races could replace the first timestamp. | A read followed by an unconditional write leaves competing writers free to update the same row. | Guard the update with revoked_at IS NULL and check ownership for zero rows. Two synchronized DELETE requests returned 204 and a subsequent repeat preserved the timestamp. |
| Simultaneous partial edits could overwrite independent fields. | Merging into an unlocked stale entity can write the older value back. | Lock the plan before reading and merging. The two-field concurrency test preserved both changes. The test exercises a race, while the row lock supplies the serialization guarantee. |

## Phase 3 — user authentication and authorization

The [security guide](CONTROL_PLANE_SECURITY.md) contains the API contract, bootstrap runbook, five diagrams and interview revision notes. See [decisions 19–24](ARCHITECTURE_DECISIONS.md#phase-3-control-plane-decisions).

- V2 and V3 upgraded the local V1 schema. The Java 21 application started, health returned UP and an anonymous profile request returned 401. The test launch used disabled admin bootstrap and left the local users table empty.
- Spring Boot 4.2.0 manages the security resource-server starter. Spring Security 7.2.0 and Nimbus JOSE JWT 10.9.1 provide password and token authentication.
- Run `./mvnw clean verify` with Java 21 and Docker. The local suite passed 21 tests (3 unit and 18 integration), with zero failures, errors or skips. It covers the initial infrastructure suite, plan values, account creation and races, validation, JWT rejection, admin provisioning, safe DTOs, pagination, authorization and health. The local count excludes the separate packaged-application restart exercise.
- Phase 3 verification did not cover Phase 4 management or gateway behavior.

- A separate packaged-application check used disposable PostgreSQL and Redis instances. With no bootstrap setting, no users existed. Opting in created a single administrator. Another startup with a changed password preserved the hash and original login. Missing required settings prevented startup. Both temporary containers and all temporary application processes were stopped.
- The review checked all three Flyway versions, BIGINT identities, role and email constraints, four TIMESTAMPTZ columns and the absence of future business tables. PostgreSQL used UTC. The development database was checked without creating or modifying real accounts.

### Implementation problems and resolutions

| Observation or risk | Cause | Resolution and evidence |
| --- | --- | --- |
| Phase 2 tests had no signing material. | The decoder now requires a private signing key even when a test only probes health. | Supply fresh random test keys through dynamic properties. The full suite passed without sourcing the development file. |
| Login omitted the authentication challenge on 401. | MVC advice and security filters wrote headers independently. | A shared helper adds WWW-Authenticate to both. HTTP tests now check the header on every expected 401. |
| Fractional lifetimes could produce inconsistent expiry metadata. | JWT timestamps and expiresIn use whole seconds. | Reject fractional-second durations and keep the documented 1-second to 24-hour range. |
| A pre-insert duplicate lookup would race. | Independent requests can both see an available address. | Use a unique constraint and targeted ON CONFLICT. The synchronized HTTP test observed one 201, one 409 and one row. |
| A character count alone accepts oversized BCrypt input. | UTF-8 characters can occupy multiple bytes. | Check code points and bytes separately. Tests accepted 36 two-byte characters and rejected 37. |
| The local run command reported exit 143 at teardown. | The review explicitly terminated the running Java process after the HTTP checks. | Logs confirmed successful startup followed by graceful shutdown. The separate Maven verification build succeeded. |

## Phase 2 local verification record

| Step | Evidence |
| --- | --- |
| 1 · Environment | Temurin 21.0.13.1, Docker 29.8.2 and Compose 5.5.1 on ARM64 macOS. |
| 2 · Build | Maven 3.10.2 compiled Java 21 bytecode (major 65). Gateway MVC 5.1.0 resolved through Cloud 2026.0.0. |
| 3 · Infrastructure | Both services healthy on loopback with separate volumes. Step 3 restart checks recovered both test markers. |
| 4 · Configuration | Private environment loaded successfully. Anonymous health hid component details. The web endpoint inventory contained only health and info. |
| 5 · Migration and startup | Fresh isolated PostgreSQL applied V1. Local restart found V1 current. HikariCP started and both service health indicators reported UP. |
| 6 · Verification | Seven integration tests passed with no errors, failures or skips, including a run with deliberately unusable development ports. The workflow passed actionlint locally. |

```mermaid
flowchart LR
    E["Private .env"] -->|Compose substitution| C["Local Compose project"]
    E -->|Shell export| A["Spring Boot on macOS"]
    A -->|Loopback ports| C
    V["Maven verify"] --> T["JUnit and Testcontainers"]
    T -->|Dynamic ports| D["Disposable PostgreSQL and Redis"]
```

The tests do not need the local Compose project or its credentials. No business behavior or performance target has been verified.

## Phase 2 Step 2 verification

The root project `com.ratelimitx:ratelimitx:0.0.1-SNAPSHOT` builds an executable JAR with entry point `com.ratelimitx.RateLimitXApplication`. The configured application name is `ratelimitx` and the default port is 8080.

### Build choices

- Maven Wrapper 3.3.4 uses scripts to download Maven 3.10.2. This keeps local and CI builds on the same Maven distribution without requiring a matching global Maven installation. Select JDK 21 separately.
- [Spring Initializr](https://start.spring.io/pom.xml?bootVersion=4.2.0&dependencies=cloud-gateway) selected Spring Cloud 2026.0.0 for Spring Boot 4.2.0. The Boot parent manages Boot dependencies and plugins. Importing the Cloud bill of materials (BOM) aligns Cloud modules and supplies Gateway 5.1.0 without individual version overrides.
- Gateway Server MVC brings in the Web MVC starter and Tomcat. The tree contains Reactor Core through Lettuce, the Redis client. It contains no WebFlux gateway or Spring WebFlux.

| Resolved component | Version |
| --- | --- |
| Boot starters including Actuator and test, Spring Data JPA and Redis | 4.2.0 |
| Spring Web MVC | 7.1.0 |
| Spring Security Core | 7.2.0 |
| Hibernate Validator | 9.1.6.Final |
| PostgreSQL JDBC | 42.7.14 |
| Flyway Core and PostgreSQL support | 12.11.0 |

### Reproduce on macOS

Run from the project root. The review used Temurin 21.0.13.1.

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export PATH="$JAVA_HOME/bin:$PATH"
./mvnw -version
./mvnw dependency:tree
./mvnw clean compile
./mvnw clean package -DskipTests
```

All four commands succeeded. The compiled entry point has Java 21 class file version 65. The JAR manifest identifies the expected start class. Maven reported HTTP 401 for prefix metadata from the Flyway community and Redgate feeds. Required dependencies resolved successfully.

At Step 2 there were no test sources. The current suite is documented under Step 6. Packaging explicitly skipped tests. Application startup, context loading, migrations and PostgreSQL and Redis integration remain unverified pending infrastructure configuration. Security and database auto-configuration remain enabled. This check covers project initialization only.

## Phase 2 Step 3 local infrastructure

Docker Compose reads [compose.yml](../compose.yml) to manage the two local data services together. Spring Boot runs separately on macOS once configured. An image is the packaged software, a container is an instance of that image and a volume keeps data outside the container's writable layer.

| Service and container | Official image | macOS endpoint → container port | Named volume and mount |
| --- | --- | --- | --- |
| postgres · ratelimitx-postgres | postgres:17.12 | 127.0.0.1:5433 → 5432 | ratelimitx_postgres_data at `/var/lib/postgresql/data` |
| redis · ratelimitx-redis | redis:8.12.2 | 127.0.0.1:6379 → 6379 | ratelimitx_redis_data at `/data` |

The pinned stable patch releases stay within PostgreSQL 17 and Redis 8 and run natively on ARM64. The host uses port 5433 to leave 5432 free. On the project bridge `ratelimitx_default`, containers use service DNS names `postgres:5432` and `redis:6379`. Only these two containers were attached during review.

### Local operation

On a fresh checkout only, copy [.env.example](../.env.example) to `.env`, restrict permissions to 600 and set a unique random POSTGRES_PASSWORD before first startup. Keep the file private. Changing it later does not rotate the password in an initialized PostgreSQL volume.

Run from the project root. Quiet validation avoids printing substituted secrets.

```sh
docker compose config -q
docker compose up -d
docker compose ps
```

Wait for both statuses to become healthy. PostgreSQL uses `pg_isready` to check readiness. Redis requires a PONG from `redis-cli ping`. Health checks report availability independently of the `unless-stopped` restart policy. An unhealthy status alone does not trigger a restart.

Use `docker compose stop` to shut down while retaining containers and data and `docker compose start` to resume. For a controlled restart use `docker compose restart postgres redis`.

### Access and durability

Both published ports bind only to IPv4 loopback. Redis listens on container interfaces without authentication. Local clients and peers on the project bridge can access it. Keep the environment on a trusted development machine. PostgreSQL trusts in-container loopback and local socket connections. Network clients use SCRAM-SHA-256.

Redis writes an append-only file (AOF) to its volume and requests disk synchronization every second. A crash can lose recent writes, so strict quota preservation is not guaranteed. The `noeviction` policy prevents memory-driven bucket eviction. At a configured memory limit, writes requiring more memory can fail. The current `maxmemory 0` sets no Redis memory cap, so host or container memory exhaustion remains possible.

### Verification results

Compose validation passed. Both containers were healthy before and after a scoped restart. PostgreSQL accepted connections, returned 1 for `SELECT 1` and matched the configured database and role. A separate TCP check through the service name verified password authentication. Redis returned PONG, reported AOF enabled with successful writes and confirmed `everysec` and `noeviction`.

A uniquely named PostgreSQL verification table and a Redis key retained their marker values through the restart. The table was dropped and the key deleted, with absence confirmed for both. Startup logs showed the local access warnings described above and no startup failures. This verifies graceful restart only. Crash recovery remains unverified. Application checks performed after Step 3 are recorded below.

## Phase 2 steps 4–6 application and test setup

### Step 4 — Configuration and secrets

Follow the [terminal instructions](../README.md#local-development). The tracked `.env.example` documents the local defaults and leaves the password blank. The ignored `.env` contains the real local values. Keep permissions at 600. Source only trusted shell-compatible files without shell tracing. Never paste resolved Compose configuration, environment dumps or credentials into logs or commits.

| Variables | Purpose |
| --- | --- |
| `SERVER_ADDRESS`, `SERVER_PORT` | Spring HTTP listener, defaulting to loopback on port 8080. |
| `POSTGRES_HOST`, `POSTGRES_PORT` | Host reachable from the macOS JVM and published port, normally loopback and 5433. |
| `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD` | Shared database identity and secret. Preserve the initialized volume's values. |
| `REDIS_HOST`, `REDIS_PORT` | Redis address seen by the JVM, normally loopback and 6379. |

Compose reads the project `.env` to interpolate the YAML. Existing shell variables can override it. Only the declared PostgreSQL settings enter the database container. Compose publishes the chosen host ports on loopback and keeps internal ports fixed. It does not export variables to the macOS JVM. Spring Boot resolves placeholders from its configuration sources, including process environment variables. It does not automatically read this file. The README subshell exports variables only for the run.

In IntelliJ, open the Maven project, set the project SDK and Maven runner to JDK 21, then create a local Application run configuration for `com.ratelimitx.RateLimitXApplication`. Use the project root as working directory. In **Environment variables**, select the local `.env` file using the environment file selector. If unavailable, supply the same variables in a private, unshared run configuration. Start Compose first, then run the application. Never share a run configuration containing secrets.

### Step 5 — Connections and migrations

HikariCP 7.1.0 reuses JDBC connections. Each instance can borrow up to 10 connections and waits up to 10 seconds for a pool slot. Redis has separate two-second connect and command timeouts. These are initial bounds. Evaluate database capacity across replicas before tuning.

Flyway 12.11.0 uses its PostgreSQL module to discover versioned SQL under `src/main/resources/db/migration/`. It records successful versions and checksums in `flyway_schema_history`. V1 revokes schema CREATE from PUBLIC, reinforcing the fresh PostgreSQL 17 default. It creates no business tables. Add subsequent `V<number>__description.sql` files alongside features. Preserve applied files and use a new migration for later changes.

Hibernate `validate` checks mapped entities against the migrated schema. At the end of Phase 2 there were no business entities. Phase 3 adds user and plan mappings. `none` skips validation, `update` mutates the schema automatically, and `create` or `create-drop` can destroy existing data. Flyway owns schema changes.

Actuator exposes only health and info over HTTP. Anonymous health reports aggregate status with component details hidden. Phase 2 used default Spring Security with generated password logging suppressed. Phase 3 replaces that access policy with a stateless bearer filter chain.

The Java 21 Wrapper launch on port 8080 applied V1 once. A second launch reported the schema up to date. A temporary loopback diagnostic run showed db and redis UP. With normal settings health returned HTTP 200 UP and anonymous JSON requests to info and env returned 401. Only the Flyway history table existed in the public schema.

### Step 6 — Testing, CI and Git

JUnit Jupiter 6.1.3 runs the suite. Unit tests can exercise pure logic without Spring or Docker. The original seven integration tests load the full application on a random port with Testcontainers 2.0.5. Dynamic properties point to disposable PostgreSQL and Redis instances on mapped ports. Real services exercise SQL, migration history, serialization and network behavior that mocks cannot verify. Test keys have unique names, expiry and explicit cleanup. The context closes before container shutdown.

The local Java 21 `./mvnw clean verify` run passed seven tests with no skips, covering context and SQL, Flyway validation and V1 history, Redis round-trip and deletion, public health, endpoint exposure, both infrastructure health indicators and anonymous access restrictions.

The initial Git branch is `main`. No remote was configured at the Phase 2 review. The Phase 3 checkout tracks origin/main. Inspect `git status --short -uall`, `git check-ignore .env` and `git remote` before publishing. The [CI workflow](../.github/workflows/ci.yml) checks pushes and pull requests targeting main on a Docker-capable Ubuntu runner. It selects Temurin 21, caches Maven downloads and runs the Wrapper through verify. It has no deployment job. Local workflow checks alone cannot establish the hosted result.

### Troubleshooting

- Check the selected JDK with `./mvnw -version`. Check Docker access with `docker version` and `docker context show`.
- Run `docker compose config -q` and `docker compose ps` for missing settings or unhealthy services. Inspect logs privately. Use `lsof -nP -iTCP:8080 -sTCP:LISTEN` to identify a port conflict.
- For unresolved placeholders, reload the trusted file in the launch environment. For authentication failures, compare the local settings privately with the original volume setup. Editing the file cannot change an existing database role.
- For migration validation errors, inspect the recorded versions and restore any edited migration from its authoritative copy. Avoid deleting volumes or disabling validation.
- For test failures, inspect `target/surefire-reports/` locally and verify that Docker can pull the pinned images. The development stack does not need to be running.

## Phase 5 implementation record

The [routing guide](GATEWAY.md) records V5, ADMIN route management, separate API key security, dynamic forwarding, transport restrictions, mock services and failure cases. Local Java 21 Wrapper verification passed 47 tests (10 unit and 37 integration, zero errors, failures or skips). The packaged application applied V5 on a disposable database. Health, rewritten GET, JSON echo, upstream 500 and gateway 504 passed with both Compose services. Previous phase results above remain historical.

Final Java 21 review passed 50 tests (10 unit and 40 integration, zero failures, skips or errors). The packaged Phase 4 application created an isolated account and key. Phase 5 preserved V1–V4 checksums, added V5, authenticated the existing key, reached both mocks and enforced live destination changes, disable, re-enable and key revocation. The [review notes](GATEWAY.md#final-review-notes) explain the additional regression tests. No rate-limit implementation or throughput measurement was included.

## Phase 6 implementation record

[Local Token Bucket](TOKEN_BUCKET.md) implemented with one user balance across routes and keys. Java 21 Wrapper clean verify passed 56 tests (15 unit and 41 integration, zero failures, errors or skips). Tests used a controlled clock, real HTTP, Spring Security and isolated Testcontainers. A 200-caller race exercised concurrent reclamation and acquisition. Final review at the 55% milestone added a concurrent HTTP test. All 57 tests passed (15 unit and 42 integration, zero failures, errors or skips). See the [verification record](TOKEN_BUCKET.md#verification) and [hosted CI](https://github.com/manglam516/RateLimitX/actions). Distributed enforcement and performance measurements remain future work.

## Phase 7 implementation record

The [Redis and Lua guide](DISTRIBUTED_LIMITING.md) records local implementation and test conditions. Java 21 clean verify passed 63 tests (15 unit and 48 integration, zero failures, errors or skips). Two separate JVMs on direct ports shared one PostgreSQL database and one Redis server. Of 40 concurrent attempts in one refill interval, ten passed and thirty received 429. Both returned 503 when the disposable Redis was paused. Direct addressing replaces the original Nginx demonstration for this phase so traffic can be attributed to each process. No load balancer was added. Final verification at the 70% milestone passed 64 tests (15 unit and 49 integration). See the [two-process outage and recovery record](DISTRIBUTED_LIMITING.md#final-verification) and [per-commit CI](https://github.com/manglam516/RateLimitX/actions). Performance remains unmeasured.

## Phase 8 implementation record

[Request logging and analytics](ANALYTICS.md) implemented locally. V7 adds metadata storage, bounded batch writes, seven-day default retention and four scoped analytics APIs. Java 21 clean verify passed 70 tests (17 unit and 53 integration, no failures, errors or skips). Two packaged gateways agreed on the same 40 owner requests and 42 system requests. PostgreSQL lock, insert failure, cleanup and recovery exercises are recorded in the guide. Final Java 21 verification at the 80% milestone passed 72 tests (19 unit and 53 integration, zero failures, errors or skips). The [shutdown review](ANALYTICS.md#shutdown-review) covers two additional worker tests. The two-JVM rerun recorded exactly 42 rows including two warm-ups. Both processes returned matching owner and system aggregates. See [Actions](https://github.com/manglam516/RateLimitX/actions) for hosted verification. No frontend or benchmark work was performed.

## Phase 9 implementation checkpoint

The [frontend dashboard](FRONTEND.md) is implemented locally. Node 26 local checks passed a clean npm install, TypeScript, ESLint, 16 Vitest tests and the Vite build. The isolated browser smoke run passed on rerun. See the guide for conditions and the earlier timeout. Hosted CI and formal phase verification remain pending. The 90% figure is the planned milestone.

## Phase 9 local verification

The [dashboard verification record](FRONTEND.md#phase-9-verification-record) supersedes the initial checkpoint. All 72 backend and 17 frontend tests passed locally. Browser checks covered user and admin tasks, shared gateway limits and failure responses. The previous intermittent admin timeout did not recur and its cause is unknown. The 90% milestone requires a successful push. Hosted CI results are tracked separately in Actions.
