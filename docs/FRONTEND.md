# Phase 9 dashboard

## Run locally

Follow the [backend instructions](../README.md) first. For administrator access follow [secure provisioning](CONTROL_PLANE_SECURITY.md#setup-and-operation). Public registration always creates a regular user. Use a separate terminal for Vite.

```sh
cd frontend
npm ci
# Optional for a non-default Spring Boot origin
cp .env.example .env.local
npm run dev
```

Only copy the example when creating a new file. Edit `BACKEND_URL` before starting Vite. Use a trusted origin such as `http://127.0.0.1:8080`, without a path or trailing slash. Restart after changing it. Open the loopback URL printed by Vite, normally `http://127.0.0.1:5173`. Keep server secrets in the backend environment. Browser build variables are readable by clients.

1. Sign in as an administrator. Under Routes create Products with prefix `/gateway/products` and approved origin `http://127.0.0.1:18081` for the local Compose mock. Check Enable immediately. New routes start disabled in this UI unless selected. No routes are preloaded. See [gateway setup](GATEWAY.md).
2. Sign out and register a user. In API keys generate a key, copy it once and store it securely. Dismissing the dialog removes the reveal. If the response was lost, inspect the list, revoke the orphaned key and create another.
3. Enter the key in Playground and send GET `/gateway/products/123?currency=INR`. Compare response quota headers with the current plan. Use only disposable data. Return to Overview and refresh after the logging worker flushes.
4. Revoke the key. The next attempt against an enabled route should return 401 while the dashboard stays signed in.

## Component and request boundaries

```mermaid
flowchart LR
    UI[BrowserRouter] --> Auth[Login or registration]
    Auth -->|Login then users/me| Session[Session context]
    Session --> Owner[Overview and keys]
    Session -->|ADMIN navigation| Admin[System usage, users, plans, routes]
    Owner --> Client[Axios with JWT]
    Admin --> Client
    Client -->|api/v1| Security[Spring Security]
    Session --> Play[Playground]
    Play -->|Fetch with API key only| Gateway[Gateway]
    Gateway --> Redis[Shared admission]
    Gateway -. best effort logs .-> DB[(PostgreSQL)]
    Security --> DB
```

| Component or decision | How it works here | Alternative and trade-off |
| --- | --- | --- |
| React and TypeScript | React renders components from state. TypeScript checks API shapes such as `Page & {keys: Key[]}` at compile time. [main.tsx](../frontend/src/main.tsx) mounts the browser application. | Plain JavaScript needs less setup but misses field mismatches. Types cannot validate live JSON, so exercise real endpoints too. |
| Vite and Tailwind | Vite serves modules during development and builds static assets. Tailwind utilities handle grids and spacing. [Shared CSS](../frontend/src/style.css) defines the navigation, responsive cards and dialogs with locally bundled Inter. | A full UI library provides more widgets and imposes more design conventions. Native dialogs handle focus and Escape with less code. |
| React Router | [App](../frontend/src/App.tsx) maps browser history to screens. Anonymous visits go to login. Only administrators mount admin routes. | Hash routes simplify static hosting but change URLs. Direct history links need an SPA fallback for UI paths on a future host. |
| Context and hooks | Context shares the active account, scoped HTTP client and logout. Local state holds forms and pending requests. [useData](../frontend/src/api.ts) cancels obsolete reads and associates results with the requested path and refresh version. | A global store or query cache can deduplicate reads but adds invalidation rules. This small console refetches after writes. Other sessions can change data between reads. |
| Resource forms | [Keys, Accounts, Plans and Routing](../frontend/src/resources.tsx) use server pages of ten, confirmations and explicit saved or failed states. Plan and route edits PATCH changed fields. | Optimistic updates feel faster but can display a rejected change as active. Waiting for confirmation adds latency and avoids that ambiguity. |
| Charts | [Overview](../frontend/src/Overview.tsx) loads Recharts on demand. An area chart shows recorded requests and limited requests beside numeric summaries. | Hand-written SVG saves bundle weight but requires custom scales, tooltips and resizing. Lazy loading delays the first chart while keeping chart code off the login screen. |

## Authentication and HTTP contracts

```mermaid
sequenceDiagram
    participant B as Browser
    participant M as Management API
    participant G as Gateway
    B->>M: Optional registration then login
    M-->>B: Bearer token and expiresIn seconds
    B->>M: GET users/me with bearer token
    M-->>B: Identity, role and plan
    B->>G: Gateway request with X-API-Key
    G-->>B: Status, quota headers if decided, body
    alt Management 401 or expiry
        B->>B: Clear session and require login
    else Gateway 401
        B->>B: Keep login and prompt to check key
    end
```

Axios is an HTTP client with response interceptors. Public login and registration use a separate client. The management client sends Authorization on fixed API paths. A 401 ends only the session that issued the call. An old response cannot evict a new login. A local timer starts from login request time using the server lifetime, so it can expire slightly early. Sleeping browser tabs may delay timers. Spring validates each protected request and controls roles and ownership. A 403 is a permission failure.

In-memory session storage sacrifices reload persistence to avoid leaving JWTs in browser storage. Logout discards local access. An already copied JWT can still work until expiry. There is no refresh or revocation endpoint. Memory cannot defeat malicious scripts, extensions or clipboard history. Use HTTPS outside loopback. Never put credentials in paths, queries or screenshots.

| Screen | Backend paths relative to /api/v1 |
| --- | --- |
| Registration and login | POST /auth/register, POST /auth/login, GET /users/me |
| Overview and System usage | GET /analytics/summary and /analytics/usage, with /admin prepended for all accounts |
| Subscription and keys | GET /plans, GET and POST /keys, DELETE /keys/{id} |
| Users and plans | GET /admin/users, PATCH /admin/users/{id}/plan with planId, PATCH /admin/plans/{id} with refillRate or burstCapacity |
| Routes | GET and POST /admin/routes, PATCH /admin/routes/{id} for edits or enabling, DELETE /admin/routes/{id} for disabling |

The [development proxy](../frontend/vite.config.ts) sends only the API and gateway prefixes to the configured server. This keeps calls same-origin without broad cross-origin permission. The gateway proxy sets a sandbox policy and prevents MIME sniffing. A static build contains no proxy. Future hosting must route these prefixes before the SPA fallback and isolate untrusted upstream content. Hosting is deferred.

[Playground](../frontend/src/Playground.tsx) uses Fetch for streaming reads with a 32 KiB text preview. It rejects off-origin paths, traversal and ambiguous encoding, omits cookies, refuses redirects and never uses the Axios bearer client. GET, HEAD and DELETE send no body. POST, PUT and PATCH take JSON. Batches send 1–20 sequential calls with a 15-second client timeout per call. Repeated writes require confirmation. Navigation cancels pending work but cannot undo a delivered request. A 401, network error or 5xx stops the batch. A 429 remains visible alongside Retry-After and the three quota headers. Explicit remaining batch requests can still run. There are no automatic retries.

A 502 suggests a transport problem, 503 may indicate uncertain Redis admission and 504 suggests a timeout. Upstreams can emit these codes too. The client shows the actual response as escaped text. Browser duration includes network time and preview reading. It differs from logged gateway latency.

## Reading the charts

Both calls use identical inclusive from and exclusive to instants. The last 24 hours use UTC hour boundaries and the last 7 or 30 days use UTC days. Partial edge buckets count only the selected range. Missing bins show zero recorded events. An entirely empty response displays an empty state. Default retention is seven days, so older bins may have expired. A delayed insert between reads can make summaries and charts briefly disagree.

For example, two admissions, one denial and one authentication failure in system usage mean four recorded requests and a rejection rate of 1/3. The authentication failure has no admission decision. A forwarded 500 counts as admitted and as an error. See [analytics definitions](ANALYTICS.md).

## Verification and troubleshooting

Run from frontend with the lockfile. The separate CI job uses Node 24 alongside Java verification.

```sh
npm ci
npm run typecheck
npm run lint
npm test
npm run build
```

Vitest runs component and helper checks in jsdom, a simulated browser DOM. Testing Library exercises visible controls. Fake timers advance expiration deterministically. A storage test originally read Node's unavailable localStorage and failed before checking persistence. Spying on Storage.setItem directly verifies the write behavior. The earlier ESLint 9 release emitted an unsupported-version warning. Both installed plugins support ESLint 10, so the lint dependencies were updated and checked again.

The separate local Chrome smoke run used Vite, a Java 21 packaged backend, disposable PostgreSQL and Redis, and a local HTTP upstream. It exercised mobile registration, login, generation, gateway forwarding, chart rendering, revocation, sign-out and desktop admin analytics, user assignment, plan editing and route creation and toggling. One repeat timed out at admin login after ten seconds. The full rerun with a sixteen-second wait passed. The cause remains uncertain. This manual check is separate from CI. No throughput or production availability conclusion follows.

## Interview revision

- **Why guard routes twice?** The browser reduces navigation errors. Anyone can call the API directly, so Spring must check the JWT, role and ownership.
- **Why separate HTTP clients?** A global bearer interceptor could send a management token through the gateway or log out a user on an invalid API key.
- **Why keep a session identifier for asynchronous errors?** A pending request can fail after another user signs in. Only an error from the active session should end it.
- **Why bound response bytes as well as request count?** A single large response could otherwise dominate memory even in a short batch.
- **Why avoid polling for exact remaining tokens from traffic charts?** Best-effort logs can lag or disappear. The Redis admission response is the current decision.
- **Why use both component and browser tests?** A stub gives deterministic edge cases. The browser catches proxy, layout and backend contract problems the stub cannot observe.

## Phase 9 verification record

The clean Java 21 build passed 72 tests. The frontend passed 17 tests, type checking, lint and production bundling. The workflow runs both jobs on pushes and pull requests to main. Local verification and the manual Chrome exercise do not predict hosted CI results.

- **Refresh consistency.** The original Refresh button advanced the analytics time window while the subscription component stayed mounted with an earlier plan. Refresh now remounts that card using the same snapshot time. A regression test changes FREE to PRO between reads and verifies the new label. This costs two additional GETs and keeps the account details independent of JWT claims.
- **Narrow screens.** Navigation used a horizontal strip that could conceal administrator actions. Links now wrap at tablet widths, as do large plan values. Chrome checks covered 340, 390 and 1400 CSS pixels. A desktop capture also showed axes before the animated area appeared. Static points now make sparse activity visible immediately, including the newest bucket.
- **Real traffic.** Two isolated runs each observed 12 denials in 20 sequential calls after warm-up. On a FREE denial the UI showed limit 10, remaining 0, refill rate 1 and Retry-After 1 second. Timing and initial balance affect the count. Controlled upstream 502 and timeout 504, temporary Redis pause 503, recovery 200 and revoked key 401 all reached the playground. The delayed server can see a closed connection when it writes after the gateway deadline.
- **Analytics.** The empty user view preceded live traffic. For 24-hour, seven-day and 30-day views the browser checked 25 owner records and compared the displayed rejection percentage with the decision counts. The revoked-key request subsequently appeared in system totals without identifying an owner. These checks used disposable infrastructure and a short wait for the batch writer.
- **Administrator timeout remains unresolved.** The earlier ten-second timeout lacked request timings. Two new runs polled Actuator health and Vite readiness before opening Chrome. Java readiness took 4.694 and 8.234 seconds. Each run repeated six admin logins with a ten-second browser wait, checking the sign-out control and populated plan. All twelve succeeded. In the second run the six login requests took 310–365 ms to response headers and the dashboard plan appeared within 792 ms of the request. This does not establish why the earlier run timed out. On recurrence, record the failing locator, readiness, login status and elapsed times for users/me and plans separately. Keep credentials, bodies and headers out of diagnostics.

**Interview question — Why wait for the plan after login?** A login response verifies credentials. The plan requires the protected identity call, navigation and a successful plans read. Checking each boundary distinguishes slow authentication from a loading or rendering failure. Increasing a fixed delay alone cannot explain the failure.

A third run after the chart update confirmed visible plotted values, the same 12 denials, and six further successful administrator sign-ins (18 overall). The copy control was checked with an isolated clipboard substitute to avoid placing credentials on the host clipboard. Browser permission prompts remain environment dependent.
