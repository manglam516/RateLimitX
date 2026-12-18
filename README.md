# RateLimitX

RateLimitX is a planned distributed API gateway and an SDE-1 portfolio project. Its central engineering question is how to enforce **one quota per user** when requests arrive through different API keys and gateway instances.

**Phase 9 · Frontend dashboard · locally verified.** Start the backend as described below, then run `cd frontend && npm ci && npm run dev` with Node 24 in a second terminal. See the [dashboard guide](docs/FRONTEND.md) for proxy settings, authentication and tests. Local checks passed 17 frontend and 72 backend tests.

**Phase 8 · Request logging and analytics · 80% milestone. All 72 local tests passed.** [Logging and analytics](docs/ANALYTICS.md) covers the four JWT-protected APIs, UTC ranges, retention, metrics and best-effort delivery. Existing environments can use the defaults. Flyway applies V7 on startup.

**Phase 7 · Distributed Redis and Lua atomicity · 70% milestone.** [Distributed Redis admission](docs/DISTRIBUTED_LIMITING.md) is the default. Two independent JVMs shared a single FREE burst in local testing. All 64 local tests passed.

**Phase 5 · API gateway and request routing · 40% milestone. All 50 local tests passed.** The [gateway guide](docs/GATEWAY.md) covers route creation, API key forwarding tests and troubleshooting. Existing checkouts should merge the five gateway settings from `.env.example` into their private `.env`. No routes are seeded. At that checkpoint requests were unmetered.

**Phase 6 · Token Bucket engine · 55% milestone.** The [Token Bucket guide](docs/TOKEN_BUCKET.md) covers per-user admission, policy changes, response headers and cleanup. All 57 local tests passed. Phase 6 used one JVM. Its local limiter remains a test reference.

**Phase 3 · User authentication and authorization · 20% milestone.** Registration, JWT login, authenticated profiles and admin-only user listing passed local verification. The Phase 3 Java 21 suite passed 21 tests. See [GitHub Actions](https://github.com/manglam516/RateLimitX/actions) for per-commit CI results.

**Phase 4 · API keys, plans and policies · 30% milestone.** The [API keys and policies guide](docs/API_KEYS_AND_POLICIES.md) covers JWT-protected key management, one-time secret delivery, plan updates and owner-scoped policy resolution. All 38 local tests passed. At the Phase 4 checkpoint API key authentication was internal only.

See the [Control Plane security guide](docs/CONTROL_PLANE_SECURITY.md) for API exchanges, one-time administrator provisioning, security diagrams and interview questions.

The gateway authenticates clients and forwards traffic to mock Product and Order services. An atomic Redis Lua decision returns HTTP 429 for excess traffic. Uncertain admission fails closed with HTTP 503.

A single Java 21 Spring Boot application handles gateway traffic and management APIs. React and TypeScript dashboards expose management and usage analytics. Development starts with one instance and later adds replicas behind Nginx.

The unverified targets are **1,000+ requests per second** and **P95 gateway overhead of 10 ms or less** under a documented workload.

| Document | What to look for |
| --- | --- |
| [Engineering blueprint](docs/ENGINEERING_BLUEPRINT.md) | Requirements, request flow, schema, API examples, security and verification |
| [Development roadmap](docs/DEVELOPMENT_ROADMAP.md) | Deliverables and completion criteria for all ten phases |
| [Architecture decisions](docs/ARCHITECTURE_DECISIONS.md) | Alternatives, rationale and limitations |

## Local development

Use JDK 21, Docker with Compose and the included Maven Wrapper. The verified macOS setup used Temurin 21.0.13.1, Maven 3.10.2, Docker 29.8.2 and Compose 5.5.1. The application uses Spring Boot 4.2.0 and Spring Cloud 2026.0.0 with Gateway Server MVC 5.1.0.

On a fresh checkout with a new database volume, create a private local configuration once. Skip this block if you already have a working `.env`. An existing volume needs its original password.

```sh
if [ ! -e .env ]; then
  (umask 077 && cp .env.example .env)
fi
```

**Required for new and existing checkouts** — follow [JWT setup](docs/CONTROL_PLANE_SECURITY.md#setup-and-operation) to generate a private signing key if one is missing. Keep administrator bootstrap disabled for normal runs.

Fill an empty database password in a private editor with a unique, randomly generated value. Use shell-safe values such as random hex. Keep the example free of secrets. Never replace a working database password when adding the JWT settings. From the project root on macOS, run the following in a trusted shell with tracing off.

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export PATH="$JAVA_HOME/bin:$PATH"
docker compose config -q
docker compose up -d --wait
(
  set -a
  . ./.env
  set +a
  ./mvnw spring-boot:run
)
```

In a second terminal, check `curl -fsS http://127.0.0.1:8080/actuator/health`. Expect status UP. Use your configured port if different. Stop the application with Ctrl+C, then use `docker compose stop` to retain local data.

For tests, select Java 21 and start Docker. Run `./mvnw clean test` or `./mvnw clean verify` for the full CI build. Testcontainers supplies isolated services without Compose or a local `.env`.

See the [development guide](docs/DEVELOPMENT_ROADMAP.md#phase-2-steps-46-application-and-test-setup) for IntelliJ, environment variables, migrations, CI and troubleshooting.
