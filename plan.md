# InstanceGuard — Implementation Plan

> Living document. Update the checkboxes and status notes as phases complete.
> Local setup, phase verification commands, and OCI deployment live in [cloud.md](cloud.md).
> Architecture decisions are in [docs/adr/](docs/adr/).

## 1. What InstanceGuard is

A small Cloud Guard for compute instances. Simulated instances/agents send security signals
(port scans, auth logs, package inventories, SSH config snapshots) to an ingestion API. A
detector applies rule logic and raises **problems** in PostgreSQL. A React dashboard lets users
browse, filter, chart, and resolve those problems.

It is deliberately a three-service system: enough moving parts to demonstrate event-driven
design, resilience, security, and observability without becoming an unmaintainable distributed
system.

### Goals

- Clean, idiomatic Java 21 / Spring Boot 4 code a senior engineer would be happy to review.
- Correctness under failure: at-least-once delivery, idempotent processing, no duplicate open
  problems, dead-letter handling, timeouts/retries/circuit breaking.
- Real relational modeling: schema constraints, partial unique index, joins, indexes, Flyway.
- AuthN/AuthZ with JWT and roles (ADMIN, VIEWER, AGENT).
- Observable by default: structured logs, health probes, Micrometer metrics.
- Runnable locally with one command; deployable to OCI Always Free; CI from day one.
- Dashboard with a deliberate **claymorphism** design system and accessible, legible data views.

### Non-goals (explicitly out of scope)

- A real host agent binary (a Python simulator plays the agent role).
- Multi-tenancy, refresh tokens, password reset, SSO/OIDC federation.
- Kubernetes / OKE, autoscaling, Kafka, or multi-region.
- Real CVE feeds — the package inventory event already carries advisory severity information.

## 2. Architecture

```mermaid
flowchart LR
    SIM[Simulator / Agent] -->|PUT instance, POST events<br/>JWT role AGENT| ING[ingestion-service<br/>:8081]
    ING -->|outbox relay<br/>publisher confirms| MQ[(RabbitMQ<br/>instanceguard.events)]
    MQ -->|manual ack, concurrency 3| DET[detector-service<br/>:8082]
    DET -->|idempotent tx<br/>upsert problems| DB[(PostgreSQL<br/>ingestion / detector / auth)]
    MQ -.->|poison / retries exhausted| DLQ[(detector.events.dlq)]
    UI[React dashboard<br/>claymorphism] -->|JWT ADMIN/VIEWER| GW[nginx gateway<br/>same origin]
    GW -->|/api/v1/**| API[problem-api<br/>:8083]
    API -->|joins + optimistic lock| DB
    API -->|RestClient + Resilience4j<br/>retry, circuit breaker, timeout| ING
    PROM[Prometheus] -.->|/actuator/prometheus| ING
    PROM -.-> DET
    PROM -.-> API
```

**Service responsibilities**

| Service | Port (local) | Owns | Notes |
|---|---|---|---|
| ingestion-service | 8081 | `ingestion.instances`, `ingestion.events` | Validates and stores events, publishes to RabbitMQ, serves internal instance lookup |
| detector-service | 8082 | `detector.rules`, `detector.problems` (detection data), `detector.processed_events` | Consumes queue, runs rules, upserts problems, handles retry/DLQ |
| problem-api | 8083 | `auth.users`, problem lifecycle columns + `detector.problem_transitions` | JWT issuer, read API, status changes, stats, instance enrichment |
| dashboard | 8080 via gateway (dev) | — | React SPA; static files served by nginx gateway |
| gateway | 80/443 (prod) / 8080 (dev) | — | nginx: serves SPA and reverse-proxies `/api` → problem-api, so no CORS |

### Stack (pinned, see ADR-0002..0005)

| Concern | Choice |
|---|---|
| Language / build | Java 21 target, Spring Boot 4.1.4, Maven 3.9.16 wrapper, multi-module reactor |
| Persistence | PostgreSQL 17, Flyway (single migration module owns all DDL), `JdbcClient` explicit SQL (no JPA) |
| Messaging | RabbitMQ 4.x, Spring AMQP, Spring Framework 7 retry policy (via Spring AMQP, no spring-retry), DLX/DLQ |
| Resilience | Resilience4j 2.4.0 (retry + circuit breaker, programmatic decorators, no AOP) around problem-api → ingestion; HTTP timeouts via `RestClient` |
| Security | Spring Security 7 OAuth2 Resource Server, Nimbus JWT (HS256), roles ADMIN / VIEWER / AGENT |
| Observability | SLF4J + Boot structured logging (JSON in prod), Actuator health probes, Micrometer + Prometheus (+ optional Grafana) |
| Frontend | React 19, TypeScript (strict), Vite, Tailwind CSS 4, TanStack Query, React Router, Recharts, Vitest + Testing Library + MSW |
| Simulator | Python 3 stdlib script |
| CI/CD | GitHub Actions, GHCR multi-arch images (linux/amd64 + linux/arm64), compose smoke test |
| Cloud | OCI Always Free Ampere A1 VM, Docker Compose prod override, Caddy TLS, systemd/cloud-init |

## 3. Repository layout

```
.
├── README.md · plan.md · cloud.md · Makefile · .env.example · .editorconfig · .gitignore
├── pom.xml                          # parent aggregator
├── mvnw · mvnw.cmd · .mvn/wrapper   # Maven wrapper (committed)
├── docs/
│   ├── adr/                         # 0001.. architecture decisions
│   └── api.md                       # endpoint reference + error contract (grows with phases)
├── shared/common-contracts/         # SecurityEvent v1, payloads, RuleCode, Severity, ProblemStatus, JWT constants
├── platform/db-migrations/          # Flyway SQL (classpath:db/migration), apply job + test dependency
├── services/
│   ├── ingestion-service/           # com.instanceguard.ingestion
│   ├── detector-service/            # com.instanceguard.detector
│   └── problem-api/                 # com.instanceguard.problemapi
├── dashboard/                       # Vite + React + TS app + nginx Dockerfile
├── simulator/                       # simulate.py (scenario driver)
├── docker/                          # Dockerfile.service (multi-stage, non-root, cache mounts)
├── deploy/oci/                      # compose.prod.yml, Caddyfile, cloud-init.yml, deploy.sh, backup.sh
├── observability/                   # prometheus.yml, Grafana provisioning (optional compose profile)
├── scripts/                         # smoke.sh, dlq-replay.sh
└── .github/workflows/               # ci.yml, deploy.yml
```

**Package conventions** (inside each service, under its root package):

```
config/       @Configuration classes (security, messaging, metrics, resilience, http clients)
domain/       entities, value objects, domain services (framework-light where practical)
web/          controllers, request/response DTOs, error handling
persistence/  repositories, JdbcClient read queries
messaging/    publishers, listeners, message converters, DLQ recoverers
```

Cross-service dependencies are limited to `instanceguard-common-contracts` (a plain jar with
Jackson annotations + Jakarta Validation API only — no Spring). Services never share entities
or repositories.

## 4. Event contract (v1, implemented in `common-contracts`)

Envelope (`type` is the polymorphic discriminator, `eventId` is the idempotency key):

```json
{
  "eventId": "2f1c9a4e-6a8b-4c1f-9f4e-0a1b2c3d4e5f",
  "instanceId": "i-sim-01",
  "type": "PORT_SCAN",
  "occurredAt": "2026-12-20T10:15:30Z",
  "schemaVersion": 1,
  "payload": { }
}
```

| Type | Payload fields | Consumed by rule(s) |
|---|---|---|
| `PORT_SCAN` | `ports: [{port 1..65535, protocol TCP\|UDP, cidr}]` | `SSH_OPEN_TO_WORLD`, `SENSITIVE_PORT_EXPOSED` |
| `AUTH_LOG` | `service SSH\|RDP\|CONSOLE`, `username`, `sourceIp`, `success` | `SSH_BRUTE_FORCE` |
| `PACKAGE_INVENTORY` | `packages: [{name, version, latestVersion?, cveIds[], maxCveSeverity?}]` | `VULNERABLE_PACKAGE` |
| `CONFIG_SNAPSHOT` | `sshRootLoginPermitted`, `sshPasswordAuthentication`, `diskEncrypted?` | `INSECURE_SSH_CONFIG` |

Guarantees enforced in the contract and at ingestion:

- `type` selects the sealed subtype (`PortScanEvent`, `AuthLogEvent`, …) via Jackson
  `EXISTING_PROPERTY`; a mismatched or unknown type is rejected.
- Payload collections are defensively copied and unmodifiable; `InstalledPackage.cveIds` is
  never null.
- Bounded payloads (`EventSchema`): ≤ 256 ports, ≤ 200 packages, ≤ 16 CVE ids per package,
  bounded string sizes, IP/IPv4-6 format guards, instance id slug regex.
- `schemaVersion` must equal `EventSchema.CURRENT_VERSION` (1) at ingestion; future versions are
  rejected with a clear error (no silent mis-processing).
- Ingestion additionally checks `occurredAt` skew (reject > 5 minutes in the future or older
  than 30 days) and that the referenced `instanceId` is registered.

## 5. Detector rules

All rules implement one strategy interface:

```java
public interface DetectorRule {
    RuleCode code();
    List<DetectedProblem> evaluate(SecurityEvent event, RuleContext context);
}
```

`List` (not `Optional`) because a single inventory event can yield one problem per vulnerable
package. `RuleEngine` receives the ordered `List<DetectorRule>` from Spring (plus enabled flags
and severity overrides loaded from `detector.rules`), filters by supported event type, and
collects findings. Rules are stateless except the brute-force rule's window counter.

| Rule code | Trigger | Severity | Dedupe key | Title |
|---|---|---|---|---|
| `SSH_OPEN_TO_WORLD` | `PORT_SCAN` has port 22 exposed to `0.0.0.0/0` or `::/0` | CRITICAL | `22/<protocol>` | SSH (port 22) open to the world |
| `SENSITIVE_PORT_EXPOSED` | World-open exposure of 3389, 3306, 5432, 6379, or 27017 | HIGH | `<port>/<protocol>` | Sensitive port `<port>` (service) exposed to the world |
| `SSH_BRUTE_FORCE` | ≥ 5 failed `SSH` logins from the same source IP on the same instance within a 60 s sliding window | HIGH | `sourceIp:<ip>` | SSH brute-force attempt from `<ip>` |
| `VULNERABLE_PACKAGE` | A reported package has `maxCveSeverity` CRITICAL or HIGH | package's max severity | `pkg:<name>` | Vulnerable package `<name>` `<version>` |
| `INSECURE_SSH_CONFIG` | `sshRootLoginPermitted == true` or `sshPasswordAuthentication == true` | MEDIUM | `ssh-config` | Insecure SSH configuration |

**World-open CIDR detection**: a small, unit-tested helper normalizes CIDR input; only prefixes
covering the entire IPv4 or IPv6 space (e.g. `0.0.0.0/0`, `::/0`, `::ffff:0:0/96` is *not*
world-open) qualify. Restricted ranges such as `10.0.0.0/8` never trigger.

**Thread-safe sliding-window counter** (`SlidingWindowCounter`):

- keyed by `(instanceId, sourceIp)` for failed SSH attempts, fixed window 60 s, threshold 5;
- `ConcurrentHashMap<WindowKey, Window>` where each `Window` guards its own `ArrayDeque<Instant>`
  with a private lock (`synchronized` block — short critical section, no contention across keys);
- `record(Instant at, long windowMillis)` returns the count of failures inside the window after
  pruning expired entries; `incrementAndGet`-style semantics; counter fires when count ≥ 5;
- memory safety: a bounded sweep (scheduled, e.g. every 5 minutes or every N records) removes
  windows whose newest entry is older than the window; unit test proves eviction and concurrent
  correctness (e.g. 8 threads × N increments, no lost updates).
- document the limitation: window state is in-memory, so it resets on detector restart; events
  are deduplicated by `eventId`, so replays cannot inflate the count.

**Rule configuration**: `detector.rules` table stores `code` (PK), `title`, `description`,
`remediation`, `default_severity`, `enabled`. `RuleEngine` skips disabled rules and uses the
configured severity. Rules remain in code; the table is configuration/metadata, not a scripting
engine.

## 6. Data model (Phase 1 owns the final DDL)

All DDL lives in `platform/db-migrations/src/main/resources/db/migration/V*.sql`.

### `ingestion` schema

- `instances` — `instance_id` PK, `hostname`, `region`, `os`, `tags JSONB`, `registered_at`,
  `last_seen_at`, `updated_at`.
- `events` — `event_id UUID PK`, `instance_id FK → instances`, `event_type`, `schema_version`,
  `occurred_at`, `received_at`, `event JSONB` (the full validated `SecurityEvent` envelope,
  published verbatim by the relay), `published_at` (nullable), `publish_attempts`.
  Index: partial `(received_at) WHERE published_at IS NULL` for the outbox relay; index
  `(instance_id, occurred_at DESC)`.

### `detector` schema

- `rules` — `code` PK, `title`, `description`, `remediation`, `default_severity`, `enabled`,
  `created_at`, `updated_at`. Seeded by migration (all five rules enabled).
- `problems` — `id UUID PK`, `instance_id`, `rule_code FK → rules(code)`, `severity`,
  `status`, `dedupe_key`, `title`, `description`, `remediation`, `evidence JSONB` (triggering
  event snapshot), `occurrence_count`, `first_seen_at`, `last_seen_at`, `closed_at`,
  `closed_by FK → auth.users`, `resolution_note`, `version BIGINT` (optimistic locking),
  `created_at`, `updated_at`.
  - **Partial unique index** `ux_problems_open (instance_id, rule_code, dedupe_key) WHERE status = 'OPEN'`.
  - Indexes for dashboard filters/sort: `(status, last_seen_at DESC)`, `(severity)`,
    `(instance_id)`, `(rule_code)`, GIN on `evidence` optional.
- `problem_transitions` — `id BIGSERIAL PK`, `problem_id FK → problems ON DELETE CASCADE`,
  `from_status`, `to_status`, `actor_user_id FK → auth.users`, `note`, `created_at`.
  Index `(problem_id, created_at)`.
- `processed_events` — `event_id UUID PK`, `event_type`, `problems_affected`, `processed_at`.
  Inserted in the same transaction as the problem writes.

### `auth` schema

- `users` — `id UUID PK`, `username UNIQUE`, `password_hash` (BCrypt), `role`
  (`ADMIN`/`VIEWER`/`AGENT`), `enabled`, `created_at`, `last_login_at`. Seeded from environment
  variables on first startup, never from migration SQL.

**Idempotent problem upsert** (detector, inside one transaction with `processed_events` insert):

```sql
INSERT INTO detector.problems (...) VALUES (...)
ON CONFLICT (instance_id, rule_code, dedupe_key) WHERE status = 'OPEN'
DO UPDATE SET
    last_seen_at = EXCLUDED.last_seen_at,
    occurrence_count = detector.problems.occurrence_count + 1,
    severity = EXCLUDED.severity,
    description = EXCLUDED.description,
    remediation = EXCLUDED.remediation,
    evidence = EXCLUDED.evidence,
    title = EXCLUDED.title,
    updated_at = now()
RETURNING id, version, (xmax = 0) AS inserted;
```

Detection upserts touch only `status = 'OPEN'` rows; status changes increment `version`.
Optimistic locking prevents a status change from racing with a detection refresh.

## 7. Reliability design (messaging, idempotency, resilience)

### 7.1 Ingestion: transactional outbox + relay

1. `POST /api/v1/events` validates the envelope/payload and the instance reference.
2. In one transaction: `INSERT INTO ingestion.events ... ON CONFLICT (event_id) DO NOTHING`.
   - Inserted → return `202 Accepted` with `status: ACCEPTED`.
   - Conflict → return `202 Accepted` (same body shape) with `status: DUPLICATE`; nothing is
     republished. Idempotent from the agent's perspective.
3. A scheduled `OutboxRelay` (default every 1 s) claims unpublished rows with
   `SELECT ... WHERE published_at IS NULL ORDER BY received_at LIMIT 20 FOR UPDATE SKIP LOCKED`,
   publishes each stored event verbatim with **publisher confirms**, and sets `published_at` on
   ack. A failed publish leaves the row unpublished and increments `publish_attempts`; the next
   tick retries. This is the single publish path, so there is no window where the database
   commits an event that is never published (no lost events during broker outages or crashes),
   and the confirmed write is the only place that marks delivery complete.

### 7.2 RabbitMQ topology

- Exchange `instanceguard.events` (topic, durable). Routing key `event.<type-lowercase>`.
- Queue `detector.events` (durable), bound `event.#`, arguments
  `x-dead-letter-exchange: instanceguard.dlx`, `x-dead-letter-routing-key: detector.events.dlq`.
- Dead-letter exchange `instanceguard.dlx` (direct, durable) → queue `detector.events.dlq`
  (durable).
- Listener container: prefetch 20, concurrency 3, Spring's `AUTO` acknowledge mode with a
  stateless retry interceptor (message acknowledged only after the listener — or its recoverer —
  returns normally; `default-requeue-rejected=false`).
- Messages are persistent, JSON content type, `__TypeId__` header avoided: the listener receives
  the raw `Message` and an explicit `SecurityEventDecoder` (`JsonMapper` → sealed contract,
  Jakarta Validator, schema version check) handles conversion. No polymorphic Java type headers
  are trusted or required.

### 7.3 Detector consumption

```
receive SecurityEvent (JSON → sealed contract)
  ├─ malformed / validation error ──────────────► AmqpRejectAndDontRequeueException → DLQ
  └─ valid
       └─ @Transactional process(event):
            INSERT processed_events(event_id) ON CONFLICT DO NOTHING
              ├─ 0 rows → duplicate → ack, metric outcome=duplicate
              └─ 1 row  → RuleEngine.evaluate(event) → upsert each DetectedProblem
                          ack, metrics outcome=ok, problems created/updated
       transient failure (DB unavailable, etc.)
            └─ retry interceptor: 3 total attempts, exponential backoff 500ms ×2 (max 2s)
                 └─ exhausted → MetricsRepublishMessageRecoverer → detector.events.dlq (headers:
                    exception message, stacktrace, original exchange/routing key; metric
                    instanceguard.dlq.messages{reason=retries_exhausted})
       non-retryable failure (anything outside the retry policy)
            └─ recoverer rethrows AmqpRejectAndDontRequeueException → broker DLX → DLQ
               (metric reason=non_retryable; poison already counted as invalid_event)
```

- `processed_events` insert + problem upserts share one transaction: either all commit or none.
- Spring Framework 7's `RetryTemplate` routes every failure to the recoverer; the recoverer
  consults the same `RetryPolicy` (`shouldRetry`) to reject non-retryable failures instead of
  treating them as exhausted retries.
- Poison messages never loop forever; they go straight to DLQ.
- DLQ inspection/replay: `scripts/dlq-replay.sh` (Phase 6/8) uses the RabbitMQ management API to
  list and move messages back to `instanceguard.events` after a fix. Alerting on DLQ depth is a
  metric (`instanceguard_dlq_depth` gauge from RabbitMQ management API or Spring AMQP queue
  info; optional stretch).

### 7.4 problem-api → ingestion instance lookup (Resilience4j)

- `InstanceClient` uses Spring `RestClient` with connect timeout 1 s, read timeout 2 s.
- Programmatic Resilience4j 2.4.0 decorators (no Spring AOP; explicit and easy to test; metrics
  bound to Micrometer with `TaggedRetryMetrics` / `TaggedCircuitBreakerMetrics`):
  - **Retry**: max 3 attempts, wait 200 ms, exponential ×2 (exponential random backoff), jitter
    0.2; retries only on I/O errors/timeouts (`ResourceAccessException`) and 5xx
    (`HttpServerErrorException`) — never on 4xx. `failAfterMaxAttempts(false)` so the breaker
    sees the final outcome.
  - **Circuit breaker**: count-based 10-call sliding window, failure-rate threshold 50%, open
    state 10 s, 3 permitted calls in half-open; 4xx (`HttpClientErrorException`) ignored by the
    breaker. It wraps the retry as one logical lookup: `decorateSupplier(cb, decorateSupplier(retry, call))`.
  - **Timeouts** (replaces a TimeLimiter): synchronous `RestClient` backed by
    `SimpleClientHttpRequestFactory` with connect timeout 1 s and read timeout 2 s; no
    `resilience4j-time-limiter` dependency is needed because the call is blocking.
- The caller's `Authorization` header is relayed (token relay); ingestion's internal endpoint
  requires an authenticated ADMIN/VIEWER token and is reachable only on the internal network.
- Fallback: `lookupInstance(id)` returns `InstanceLookup(instance, degraded)`. HTTP 200 →
  `(instance, false)`; 404 → `(null, false)` (valid answer, instance not registered); timeout,
  5xx, other 4xx, or open circuit → `(null, true)`. The problem detail response still succeeds
  with `"instance": null, "instanceLookupDegraded": true`. The dashboard renders a subtle
  "instance details unavailable" note instead of failing.

## 8. API surface

All errors use **RFC 9457 Problem Details** (`application/problem+json`) with extensions `code`
and `traceId`; validation errors add `errors[]` (`field`, `message`). Domain DTOs are named
`ProblemSummary`/`ProblemDetailResponse` to avoid confusion with the RFC term.

### ingestion-service (`:8081`)

| Method & path | Role | Purpose |
|---|---|---|
| `PUT /api/v1/instances/{instanceId}` | AGENT, ADMIN | Idempotent register/update of instance metadata (`hostname`, `region`, `os`, `tags?`) |
| `POST /api/v1/events` | AGENT, ADMIN | Validate/store/publish one event → `202` `{eventId, status: ACCEPTED\|DUPLICATE}` |
| `GET /internal/v1/instances/{instanceId}` | ADMIN, VIEWER (internal only) | Instance metadata for problem-api enrichment |

Status codes: `400` validation/unsupported schema version, `404` unknown instance, `401/403`
auth, `413` oversized payload, `415` wrong content type, `503`/no — event stays in outbox and is
published by the relay, so ingestion still returns `202`.

### detector-service (`:8082`)

No business HTTP API. Actuator (`/actuator/health/{liveness,readiness}`, `/actuator/prometheus`,
`/actuator/info`) on the internal network only.

### problem-api (`:8083`)

| Method & path | Role | Purpose |
|---|---|---|
| `POST /api/v1/auth/login` | public | `{username, password}` → `{token, tokenType: "Bearer", expiresAt, username, role}`; `401` on bad credentials |
| `GET /api/v1/auth/me` | any authenticated | Current user id, username, role |
| `GET /api/v1/problems` | ADMIN, VIEWER | Paginated, filtered, sorted list (see params below) |
| `GET /api/v1/problems/{id}` | ADMIN, VIEWER | Full detail: rule text/remediation, evidence snapshot, transitions timeline, enriched instance (or degraded) |
| `PATCH /api/v1/problems/{id}/status` | **ADMIN** | `{status: RESOLVED\|DISMISSED, note?}` + `If-Match: "<version>"`; `200` updated detail |
| `GET /api/v1/problems/stats` | ADMIN, VIEWER | Totals and breakdown by severity and status (for dashboard chart/cards) |
| `GET /api/v1/rules` | ADMIN, VIEWER | Rule metadata for labels and filter options |

**List parameters**: `status`, `severity`, `ruleCode`, `instanceId`, `q` (title/description
contains), `from`, `to` (ISO instants on `last_seen_at`), `page` (0-based, default 0), `size`
(default 20, max 100), `sort` (`lastSeenAt|firstSeenAt|severity|createdAt`, `,asc|desc`; default
`lastSeenAt,desc`; always tie-broken by `id` for stable pagination). Unknown enum/filter values
→ `400`.

**Status transitions**: only `OPEN → RESOLVED` and `OPEN → DISMISSED` are allowed. Errors:
`409 INVALID_TRANSITION`, `412 PRECONDITION_FAILED` (stale `If-Match`), `428 PRECONDITION_REQUIRED`
(missing `If-Match`), `404 PROBLEM_NOT_FOUND`, `403 FORBIDDEN` (VIEWER). The transition is
recorded with actor and optional note in the same transaction.

**Read queries (joined, via `JdbcClient`)**:

- list: `detector.problems p JOIN detector.rules r ON r.code = p.rule_code`, dynamic filters,
  `ORDER BY` allow-listed column + `id`, `LIMIT/OFFSET` with a count query;
- detail: problems ⟷ rules, transitions ⟷ users (`actor username`), evidence JSONB;
- stats: `GROUP BY severity` with `FILTER (WHERE status = 'OPEN' / 'RESOLVED' / 'DISMISSED')`.

### Auth model

- problem-api issues HS256 JWTs signed with `JWT_SECRET` (≥ 32 bytes raw key material).
  `NimbusJwtEncoder.withSecretKey(...).algorithm(MacAlgorithm.HS256)`; claims `iss=instanceguard`,
  `sub=username`, `uid`, `role`, `iat`, `exp` (`JWT_TTL`, default `PT1H`, truncated to seconds).
- ingestion and problem-api both configure an OAuth2 resource server with
  `NimbusJwtEncoder`/`NimbusJwtDecoder.withSecretKey(...)` (HS256), issuer validation, and a
  `JwtAuthenticationConverter` mapping `role` → `ROLE_<role>`. problem-api additionally runs a
  custom `TokenClaimsValidator` (issuer, non-blank subject, `role` in `UserRole`, `uid` valid UUID).
- Authorization: `@EnableMethodSecurity` + `@PreAuthorize` on service methods plus URL rules;
  default-deny for unknown paths. Stateless sessions, CSRF disabled (Bearer token API). The
  security filter chain and `@RestControllerAdvice` share `ProblemFactory`/`SecurityProblemWriter`
  so 401/403 use the same RFC 9457 envelope (`code`, `traceId`).
- Login is handled by an explicit `AuthService`: `BCryptPasswordEncoder.matches` against the
  stored hash, with a dummy-hash comparison for unknown usernames to equalize timing; no
  `DaoAuthenticationProvider`. Seeded users are created transactionally by a startup runner only
  when `auth.users` is empty (guarded by a PostgreSQL advisory lock), reading `SEED_*` env values.
- Read/write split: `@Transactional` `ProblemStatusService` (ADMIN only) handles `If-Match`
  parsing, conditional update, audit insert, and metrics; `ProblemReadService` is non-transactional
  so remote instance enrichment never holds a database connection.
- Known tradeoff (documented): shared symmetric secret across services and Bearer token in
  `sessionStorage` on the SPA. Hardening path: RSA/EC keypair for issuer/verifier separation and
  httpOnly cookie/BFF, short expiry + refresh tokens.

## 9. Observability

**Structured logging**

- Local: readable console pattern including correlation id. Prod: JSON via Boot's built-in
  structured logging (`logging.structured.format.console=ecs`) — no extra encoder dependency.
- HTTP: `CorrelationIdFilter` reads/generates `X-Correlation-Id`, puts it in MDC, echoes it in the
  response. Detector puts `eventId`, `instanceId`, `ruleCode` in MDC per message and clears it
  after. No secrets, tokens, passwords, or raw payloads beyond safe identifiers are logged.

**Health & metrics**

- Actuator health groups `liveness` and `readiness`; compose healthchecks and Caddy/CI smoke use
  them.
- Prometheus endpoint on each service (`/actuator/prometheus`, internal only); optional compose
  `observability` profile runs Prometheus + provisioned Grafana dashboard.

| Metric | Service | Tags |
|---|---|---|
| `instanceguard.events.ingested` | ingestion | `type`, `outcome=accepted\|duplicate` |
| `instanceguard.events.publish.failed` | ingestion | `type` |
| `instanceguard.outbox.unpublished` (gauge) | ingestion | — |
| `instanceguard.events.processed` | detector | `type`, `outcome=ok\|duplicate\|failed` |
| `instanceguard.problems.changed` | detector | `rule`, `severity`, `action=created\|updated` |
| `instanceguard.detection.duration` (timer) | detector | `rule` |
| `instanceguard.dlq.messages` | detector | `reason` |
| `instanceguard.problem.status.changes` | problem-api | `to=RESOLVED\|DISMISSED` |
| `instanceguard.instance.lookup` (timer) | problem-api | `outcome=success\|fallback` |
| Resilience4j circuit breaker / retry metrics | problem-api | auto via Micrometer binding |

## 10. Frontend design system — Claymorphism

The dashboard is intentionally *clay*: soft, tactile, pastel surfaces with layered shadows and
pressed-in interactions. Applied with discipline so data remains crisp and accessible.

### Tokens (Tailwind 4 `@theme` + CSS variables in `dashboard/src/styles/theme.css`)

| Token | Value (light theme) | Usage |
|---|---|---|
| `--clay-canvas` | `#EEF1FF` | app background (subtle periwinkle) |
| `--clay-surface` | `#F7F8FF` | cards, panels |
| `--clay-surface-sunken` | `#E7EAFB` | pressed controls, input wells, table header |
| `--clay-ink` | `#1F2340` | primary text (contrast ≥ 12:1 on surface) |
| `--clay-ink-muted` | `#4D5478` | secondary text (≥ 4.5:1 on surface) |
| `--clay-border` | `#FFFFFF` at 70% | inner highlight edge |
| `--clay-shadow-light` | `rgba(255,255,255,0.9)` | top-left inner highlight |
| `--clay-shadow-dark` | `rgba(146,156,214,0.55)` | bottom-right inner shade + drop |
| severity | CRITICAL `#C62828` / high `#D9480F` / medium `#A16207` / low `#0F766E` | text/badges on soft tinted pills (`#FDECEC`, `#FFF1E6`, `#FEF7E0`, `#E6F6F2`) |
| status | OPEN `#B45309`, RESOLVED `#15803D`, DISMISSED `#5B6178` | clay pills |
| radius | `--radius-clay: 1.5rem`, `--radius-pill: 999px` | cards / buttons & chips |
| font | Plus Jakarta Sans (headings, via `@fontsource`), Inter (body/data) | bundled locally, no runtime CDN |

Shadow recipes (composable utilities `clay-raised`, `clay-pressed`, `clay-inset`):

```css
.clay-raised  { box-shadow: 0 12px 24px -10px var(--clay-shadow-dark),
                             inset 4px 4px 10px var(--clay-shadow-light),
                             inset -6px -6px 14px var(--clay-shadow-dark); }
.clay-pressed { box-shadow: inset 6px 6px 12px var(--clay-shadow-dark),
                             inset -4px -4px 10px var(--clay-shadow-light); }
.clay-inset   { background: var(--clay-surface-sunken);
                box-shadow: inset 3px 3px 7px var(--clay-shadow-dark),
                            inset -3px -3px 7px var(--clay-shadow-light); }
```

Rules: shadows use `box-shadow` only (no `backdrop-filter`, no blur filters beyond the shadow
blur) for compositor-friendly rendering. Motion is limited to 150–200 ms press/lift transitions
and disabled under `prefers-reduced-motion`. Active/pressed state uses `clay-pressed`; hover uses
a slightly lifted shadow; focus uses a 3px `#4F46E5` ring plus offset so it is never hidden by the
clay shadow.

### Component treatment

| Element | Clay treatment |
|---|---|
| Login page | Centered clay card on a soft gradient canvas with organic blurred-free pastel blobs (CSS radial gradients), logo mark, pressed-in inputs, chunky primary button, error banner as tinted clay pill |
| App shell | Top bar with brand, user chip (role badge), sign-out; left/top nav pills; content max-width grid |
| Summary cards | Three/four raised clay tiles: Open total, Critical/high open, Resolved (7d or total), Instances affected — big numerals, muted labels, tiny clay icon wells |
| Filter bar | Rounded clay panel; inputs/selects as `clay-inset` wells; filter chips as pressed-in pills with an × to remove; "Clear" ghost button; search field |
| Problems table | Clay container; **flatter rows** (no inner shadows on rows) with strong text contrast, generous 56px row height, hover tint, keyboard-focusable rows/links; sticky header with sunken background; severity and status as clay pills; right-aligned occurrence count; pagination as pill buttons with pressed active state |
| Actions | Resolve (primary green clay button), Dismiss (neutral clay button), Confirm inside a small clay dialog with optional note; disabled during mutation; pressed feedback |
| Severity chart | Recharts stacked bar (open/resolved/dismissed per severity) or donut using semantic colors with rounded corners inside a clay card, custom clay tooltip, legend as pill chips; loading skeleton as pulsing clay blocks |
| Detail page | Stack of clay cards: header (title, severity/status pills, metadata), description + remediation, triggering evidence (pretty JSON with sunken clay code well), instance card (or degraded note), timeline of transitions (clay dots + connector line) |
| Toasts | Bottom-right clay pills, auto-dismiss, `role="status"` |
| Empty/error/loading | Illustrated clay empty state, retry-able error card, skeleton placeholders (shimmer via opacity only) |

### Accessibility & quality guardrails

- WCAG 2.1 AA: text contrast ≥ 4.5:1 (large ≥ 3:1) measured against the actual surface color
  behind it — shadows never carry meaning alone (icon + text labels for severity/status).
- Full keyboard flow: skip link, focus-visible rings everywhere, Enter/Space on row links, dialog
  focus trap + Escape, `aria-live` for toasts and async result counts.
- Semantic HTML (`table`, `th scope`, `form`, `label` bindings, `button` vs `a`), page titles,
  `lang="en"`, landmark regions.
- Reduced motion support, no color-only encoding of status, responsive layout (table collapses
  gracefully to stacked clay cards below `md`).
- Light theme only in v1; tokens are CSS variables so a dark clay theme can be added later.

### Pages & data flow

- `/login` — posts to `/api/v1/auth/login`, stores token in `sessionStorage` (documented
  tradeoff), redirects to the originally requested path.
- `/problems` — URL-synced filters/pagination/sort (`useSearchParams`), TanStack Query keys per
  filter set, background refetch every 15 s, stats query for chart + cards.
- `/problems/:id` — detail query, ADMIN actions with `If-Match` version from the loaded response,
  cache invalidation of detail + list + stats after mutation; 412 triggers refetch and an
  explanatory toast.
- Role awareness: VIEWER sees the same pages without mutation controls; API still enforces.
- Typed API layer in `src/api/` (`http.ts` fetch wrapper, `auth.ts`, `problems.ts`, `types.ts`),
  Zod validation of responses? — decision at Phase 5: plain TS types mirroring documented
  contract plus a small runtime guard for critical enums; keep bundle lean.

## 11. Testing strategy

| Layer | Tools | What is proven |
|---|---|---|
| Contract | JUnit 6, AssertJ, Jackson 3, Hibernate Validator | JSON round trips, discriminator handling, validation limits, defensive copies |
| Rule units | JUnit 6, AssertJ, Mockito where collaboration is needed | Each rule: match/no-match, boundary values (port ranges, window edge at exactly 59s/60s, 4 vs 5 failures, severity thresholds), multi-finding inventories, dedupe keys |
| Concurrency | JUnit 6, `ExecutorService`, `CountDownLatch` | `SlidingWindowCounter` under parallel access has no lost updates; expiry & eviction |
| Migrations | Testcontainers PostgreSQL, Flyway | All migrations apply on an empty DB; partial unique index rejects duplicate OPEN problems; seeded rules exist |
| Service integration | `@SpringBootTest` + Testcontainers PostgreSQL + RabbitMQ + Awaitility | Ingestion: API → row → published message; duplicate event not republished; relay republishes unpublished rows. Detector: publish → problem row; duplicate delivery processed once; poison → DLQ; transient failure retried then DLQ; upsert increments occurrence. problem-api: joins, filters, pagination, transitions, optimistic locking, stats |
| Web/security slices | MockMvc + `@WebMvcTest`/full context with Testcontainers DB | 401/403/404/409/412/428 by role, validation 400 bodies, consistent RFC 9457 shape |
| Resilience | Local stub HTTP server (or MockWebServer) | Retry only on 5xx/timeouts, not 4xx; breaker opens after threshold; fallback returns degraded detail; half-open recovery |
| Frontend | Vitest, React Testing Library, MSW | Filter interactions, role-gated actions, error/empty/loading states, chart renders with stats fixture, auth redirect logic |
| Full stack | Docker Compose + simulator + `scripts/smoke.sh` | Fresh stack migrates, simulator triggers all 5 rules, login works, problems visible via API; CI job runs this |

Testcontainers singleton pattern with reuse where possible to keep local feedback fast; tests are
hermetic against real PostgreSQL and RabbitMQ (no H2, no embedded brokers).

## 12. CI/CD

- `.github/workflows/ci.yml` on every push/PR:
  1. **backend** — `./mvnw -B verify` (unit + Testcontainers integration tests) with Maven cache;
     uploads surefire reports on failure.
  2. **frontend** — `npm ci`, `npm run lint`, `npm run typecheck`, `npm run test`, `npm run build`
     in `dashboard/` (once the dashboard exists).
  3. **docker** — buildx build of the 4 images (`ingestion-service`, `detector-service`,
     `problem-api`, `dashboard`); push to `ghcr.io/<owner>/<repo>/<image>` only on `main` tags,
     **multi-arch linux/amd64 + linux/arm64** (OCI A1 is ARM64).
  4. **compose-smoke** — `docker compose up -d --wait`, run simulator scenarios, run smoke
     assertions, dump logs and tear down; executes on PR/main once compose exists.
- `.github/workflows/deploy.yml` — `workflow_dispatch` (and optionally tag `v*`); SSH to the OCI
  VM, `git pull` of deploy bundle or SCP, `docker compose pull`, `up -d`, smoke check; requires
  repository secrets `OCI_HOST`, `OCI_USER`, `OCI_SSH_KEY` (not needed until Phase 7).
- I will not push from the local machine; the owner reviews and pushes. Once pushed, Actions run.

## 13. Phases

Status: **Phase 3 complete** (2026-12-20). One phase at a time; each ends with green
`./mvnw verify` / frontend checks, docs updated, and a local commit (never pushed by the agent).
Detailed runbooks and commands per phase: [cloud.md](cloud.md).

### Phase 0 — Foundations & skeleton ✅

- [x] Git repo (already initialized with `origin`), `.gitignore`, `.editorconfig`, `.env.example`
- [x] `plan.md`, `cloud.md`, `README.md`, ADRs 0001–0005
- [x] Maven wrapper 3.9.16, parent POM (Boot 4.1.4, Java 21, enforcer), five modules
- [x] `common-contracts`: sealed `SecurityEvent` v1 + payloads + validation, problem/security enums
- [x] Contract tests (round trip, discriminator, validation, defensive copies) — 8 tests green
- [x] Minimal service bootstraps (main classes, `application.yml`, actuator health)
- [ ] CI workflow file — deferred to Phase 7 (no dashboard/compose yet to build); local build is
      green

### Phase 1 — Data platform & local infra ✅

- [x] `docker-compose.yml` dev services: PostgreSQL 17 (volume, healthcheck), RabbitMQ 4.4
      management (volume, healthcheck), one-shot `migrate` job using `flyway/flyway:12.4.0-alpine`
- [x] Flyway `V1__schema.sql` (schemas, tables, constraints, indexes) and `V2__seed_rules.sql`
      (5 rules) — verified both on Testcontainers and through the compose `migrate` job
- [x] Migration tests (6): migration order, schemas/tables/indexes, seeded rules, partial unique
      index semantics, closed-problem check constraint, event → instance FK
- [x] `docs/architecture.md` (ERD, invariants, SQL patterns, index catalogue)
- [x] Shared Testcontainers singleton helper (`platform/test-support`, PostgreSQL + RabbitMQ)
      used by the ingestion integration suite; `TestJwt` HS256 helper mirrors the contract
- [x] **Exit met:** `docker compose up -d postgres rabbitmq` healthy; `./mvnw verify` green;
      migrations proven on an empty database

### Phase 2 — Ingestion service ✅

- [x] Dependencies: `JdbcClient` (not JPA — tiny write set, explicit SQL), AMQP, OAuth2 resource
      server, Micrometer Prometheus, Testcontainers via `platform/test-support`
- [x] Security config: stateless JWT resource server (`AGENT`/`ADMIN` for `/api/v1/**`,
      `ADMIN`/`VIEWER` for `/internal/v1/instances/**`), `@PreAuthorize` on service methods,
      RFC 9457 401/403 handlers, any other path requires authentication
- [x] `PUT /api/v1/instances/{id}` idempotent upsert (preserves `registered_at`)
- [x] `POST /api/v1/events`: sealed-contract Jackson binding, bean validation, schema version
      check, future-skew/age check, instance existence, idempotent `ON CONFLICT DO NOTHING`
      insert → `202 {eventId, status: ACCEPTED|DUPLICATE}`
- [x] RabbitMQ topology declarables (durable topic exchange, durable queue with DLX args, DLQ);
      `OutboxPublisher` sends stored JSON verbatim, persistent, with mandatory flag and waits
      for publisher confirms; nacks/timeouts/returns raise `PublishFailedException`
- [x] `OutboxRelay` (`@Scheduled`, `FOR UPDATE SKIP LOCKED`, batch claim); failed publish stays
      unpublished, increments `publish_attempts`, counted by metric, retried next tick
- [x] `GET /internal/v1/instances/{id}` for problem-api enrichment
- [x] RFC 9457 `ApiExceptionHandler` + `SecurityProblemWriter`, `CorrelationIdFilter`
      (`X-Correlation-Id` header/MDC, `traceId` extension), 1 MiB body limit filter (413),
      structured log pattern with correlation id, all §9 ingestion metrics
- [x] Tests: 7 validator unit tests, 13 Testcontainers integration tests (accepted → row +
      confirmed message, duplicate → one message + counter, relay failure/retry, validation,
      404/400/405/413/415, 401/403 security matrix, health probes, Prometheus scrape)
- [x] **Exit met:** AGENT-posted event stored then relayed with confirm to `detector.events`;
      duplicate not republished; metrics exposed on `/actuator/prometheus`

### Phase 3 — Detector service ✅

- [x] Dependencies: `JdbcClient` (no JPA/Flyway runtime; DDL owned by `platform/db-migrations`),
      AMQP, Spring Framework 7 retry policy via Spring AMQP (no spring-retry), Validation,
      Actuator + Prometheus, PostgreSQL driver, Testcontainers via `platform/test-support`
- [x] RabbitMQ topology (main queue, DLX/DLQ), listener factory (prefetch 20, concurrency 3,
      `AUTO` ack, `default-requeue-rejected=false`), explicit `SecurityEventDecoder` for the
      sealed contract (headers ignored, bean validation + schema version), stateless retry
      interceptor + `MetricsRepublishMessageRecoverer` (retryable DB failures → republish after
      exhaustion; non-retryable/poison → rejected so the broker dead-letters immediately)
- [x] `EventProcessor`: one transaction with `processed_events` idempotency + rule evaluation +
      problem upsert; `problems_affected` recorded; duplicate outcome skips evaluation
- [x] `DetectorRule` strategy, `RuleEngine`, `RuleContext`, `DetectedProblem`; five rules
      (`SSH_OPEN_TO_WORLD`, `SENSITIVE_PORT_EXPOSED`, `SSH_BRUTE_FORCE`, `VULNERABLE_PACKAGE`,
      `INSECURE_SSH_CONFIG`) with catalogue-driven copy/severity/enabled flag refreshed from
      `detector.rules`
- [x] `SlidingWindowCounter` (thread-safe half-open window, key cap) + scheduled eviction sweep;
      brute-force window keyed by instance + source IP, 5 failures → HIGH, 20 → CRITICAL
- [x] Problem upsert repository (native SQL/`JdbcClient`, `ON CONFLICT ... WHERE status='OPEN'`,
      `LEAST`/`GREATEST` seen timestamps, `xmax = 0` created flag), metrics per rule/outcome
      (`events.processed`, `problems.changed`, `detection.duration`, `dlq.messages`)
- [x] Tests: 14 table-driven rule unit tests, 7 sliding-window concurrency/eviction tests,
      6 decoder tests, 11 Testcontainers integration tests (all rule paths, duplicate delivery
      once, refresh/first/last-seen, closed-then-recur, disabled rule, poison → DLQ, transient
      failure retried 3× then republished to DLQ, health probes + Prometheus scrape)
- [x] **Exit (service boundary) met:** messages in the ingestion relay's exact wire format
      produce the expected problem rows and DLQ behaviour; the full HTTP → ingestion → detector
      → problem-api path is exercised by the Phase 6 compose smoke test

### Phase 4 — Problem API, auth, resilience ✅

- [x] Dependencies: `JdbcClient` (no JPA; Flyway/DDL owned by `platform/db-migrations`),
      security resource server + `JwtEncoder`/`NimbusJwtEncoder`, springdoc is not published for
      Spring Boot 4 so the contract is `docs/api.md` + hand-maintained `docs/openapi.yaml`,
      Resilience4j 2.4.0 (`retry`, `circuitbreaker`, `micrometer`; programmatic decorators, no
      AOP, no time-limiter jar), Micrometer + Prometheus
- [x] `UserRepository` (explicit SQL over `auth.users`), BCrypt, login/me endpoints, JWT issuing
      (HS256 via `NimbusJwtEncoder`, second-truncated `iat`/`exp`) + decoder validation
      (`JwtValidators.createDefaultWithIssuer` + custom `TokenClaimsValidator`), stateless
      security chain with URL rules + `@EnableMethodSecurity`, `AuthService` with dummy-hash
      timing equalization, transactional seeding runner guarded by `pg_advisory_xact_lock`
- [x] Problem read model: list query with filters/sort/pagination (`ProblemQueryParser`
      validates every raw parameter together; allow-listed sort fields with `id ASC` tie-break;
      severity urgency rank via `CASE`; literal `strpos` substring search for `q`); detail joins
      (rule copy, evidence JSONB, transitions + actor username); stats always containing all
      statuses/severities
- [x] Status transition domain service: `ProblemStatusService` (`@Transactional`,
      `@PreAuthorize("hasRole('ADMIN')")`) with `If-Match` parsing (428 missing / 400 malformed),
      conditional optimistic-lock update (`WHERE id = :id AND version = :version AND status = 'OPEN'`),
      stale-version 412 with `currentVersion`, 409 `INVALID_TRANSITION`, audit transition insert,
      counter `instanceguard.problem.status.changes{to=...}`
- [x] `InstanceClient` (RestClient + token relay + connect/read timeouts) decorated with
      Resilience4j retry then circuit breaker (4xx ignored by breaker; breaker wraps the retry as
      one logical call), meters bound via `TaggedRetryMetrics`/`TaggedCircuitBreakerMetrics`,
      `InstanceLookup(instance, degraded)` fallback and `instanceLookupDegraded` in detail;
      timer `instanceguard.instance.lookup{outcome=success|fallback}`
- [x] Error contract: RFC 9457 `application/problem+json` with `code`, `traceId`, `errors[]`,
      `currentVersion`; shared between filter-chain 401/403 writer and `ApiExceptionHandler`
      (including `HandlerMethodValidationException`, type mismatch, unreadable JSON field paths,
      405/415/404, generic 500); correlation id filter (MDC + echoed header), structured logging,
      actuator health probes + Prometheus
- [x] Tests: 15 Testcontainers `ProblemApiIntegrationTest` (login/me/bad credentials, seeding
      idempotency/validation, security matrix 401/403/expired/wrong-secret/AGENT/VIEWER/ADMIN,
      list filters/sort/pagination/invalid params, detail enrichment + 404/500 degraded, resolve/
      dismiss with If-Match 200/412/428/400/409/404, note trimming/actor/meter/version, concurrent
      race exactly one 200 + one 412, stats, rules, health/Prometheus), 5
      `InstanceClientResilienceTest` (stub HTTP server: retry 5xx, no retry 4xx, timeouts, breaker
      open short-circuit + half-open recovery, meter binding, token relay), 7
      `TokenClaimsValidatorTest`
- [x] **Exit met:** `docs/api.md` + `docs/openapi.yaml` match the controllers and error contract;
      `./mvnw -B verify` green across all modules

### Phase 5 — Dashboard (claymorphism)

- [x] Scaffold Vite + React 19 + TS strict + Tailwind 4 + Router + TanStack Query + Recharts; ESLint/Prettier; theme tokens and clay utilities; fonts bundled
- [x] API layer, auth context (sessionStorage token, 401 handling), protected routes, role hook
- [x] Login page, app shell, toasts
- [x] Problems page: summary cards, severity chart, filter bar (URL state), table, pagination, sorting, loading/empty/error, background refetch, responsive collapse
- [x] Detail page: clay cards, evidence viewer, instance card/degraded state, transitions timeline, ADMIN resolve/dismiss dialog with note and `If-Match`
- [x] Vitest + RTL + MSW tests; a11y checks (labels, focus, contrast) and keyboard pass
- [x] Dockerfile (build → nginx) and dev proxy config
- [x] **Exit:** lint/typecheck/test/build green; usable against local stack; screenshots for README

- [ ] Scaffold Vite + React 19 + TS strict + Tailwind 4 + Router + TanStack Query + Recharts;
      ESLint/Prettier; theme tokens and clay utilities; fonts bundled
- [ ] API layer, auth context (sessionStorage token, 401 handling), protected routes, role hook
- [ ] Login page, app shell, toasts
- [ ] Problems page: summary cards, severity chart, filter bar (URL state), table, pagination,
      sorting, loading/empty/error, background refetch, responsive collapse
- [ ] Detail page: clay cards, evidence viewer, instance card/degraded state, transitions
      timeline, ADMIN resolve/dismiss dialog with note and `If-Match`
- [ ] Vitest + RTL + MSW tests; a11y checks (labels, focus, contrast) and keyboard pass
- [ ] Dockerfile (build → nginx) and dev proxy config
- [ ] **Exit:** lint/typecheck/test/build green; usable against local stack; screenshots for README

### Phase 6 — Simulator, full Compose, observability, DX

- [ ] `simulator/simulate.py`: login as agent, register instances, scenarios for all 5 rules,
      healthy traffic, duplicate event, malformed events (DLQ), CLI flags (`--scenario`, `--url`)
- [ ] Compose: `migrate` one-shot job (`flyway/flyway` running migration SQL) → services
      `depends_on` healthy/completed; named networks; only gateway publishes ports in prod
- [ ] `dashboard` nginx gateway config: static SPA + `/api` proxy (+ security headers); dev Caddy
      for local HTTPS optional
- [ ] Healthchecks, restart policies, log rotation, memory limits appropriate to free VM
- [ ] `observability` profile: Prometheus scrape config + Grafana with provisioned datasource and
      InstanceGuard dashboard JSON (events processed, failures, problems by severity, DLQ)
- [ ] `Makefile` (`up`, `down`, `logs`, `test`, `demo`, `smoke`, `reset`), `scripts/smoke.sh`,
      `scripts/dlq-replay.sh`
- [ ] **Exit:** fresh clone → `make up && make demo` → login → problems + chart; smoke script green

### Phase 7 — CI/CD, OCI deployment, documentation

- [ ] `.github/workflows/ci.yml` (backend, frontend, multi-arch docker push, compose smoke)
- [ ] `.github/workflows/deploy.yml` (manual/tag SSH deploy)
- [ ] `deploy/oci/`: `cloud-init.yml` (Docker, swap, firewall, directory), `compose.prod.yml`,
      `Caddyfile`, `deploy.sh`, `backup.sh`, restore steps
- [ ] Provision OCI Always Free resources (with owner): VCN + security list, A1 VM, SSH key,
      Docker, GHCR pull, `.env` (chmod 600), DNS/TLS (domain or sslip), deploy
- [ ] Validate: public HTTPS URL, healthchecks, smoke over internet, reboot survival, backup +
      restore drill
- [ ] Final README (architecture diagram, screenshots, API examples, tradeoffs, roadmap) and
      finalize `cloud.md` with what was actually provisioned
- [ ] **Exit:** green CI, live deployment, documented operations

### Phase 8 — Optional stretch (only if time allows)

- [ ] DLQ replay admin endpoint/UI with audit trail
- [ ] k6 load test script + result summary
- [ ] Login rate limiting and refresh-token rotation
- [ ] Terraform for OCI resources instead of manual/cloud-init steps
- [ ] Dependency/image vulnerability scanning, Dependabot, SBOM
- [ ] Dark clay theme, instance filter dropdown backed by ingestion list endpoint

## 14. Risks and mitigations

| Risk | Mitigation |
|---|---|
| Spring Boot 4 API differences (Jackson 3, Security 7, JUnit 6) | Compile/test every small step; APIs verified against the resolved BOM, not Boot 3 memory |
| OCI A1 capacity unavailable in chosen region | Try alternate Always Free-eligible regions/ADs, retry over time; images are multi-arch; runbook in cloud.md |
| Docker publishes ports past host firewall | Prod compose publishes only gateway; DB/broker/apps on internal network only; OCI security list restricts 22 to owner IP |
| Dual-write DB/queue losing or duplicating events | Transactional outbox + relay, publisher confirms, idempotent eventId at both ends, transactional `processed_events` |
| Duplicate OPEN problems under concurrency | Partial unique index + `ON CONFLICT ... WHERE status='OPEN'` upsert in one transaction |
| In-memory brute-force window lost on restart | Acceptable and documented; eventId dedupe prevents replay inflation; future extension: Redis-backed window |
| Shared HS256 secret compromise | ≥ 32-byte secret from env only, never committed; rotation procedure in cloud.md; RSA split noted as hardening |
| Claymorphism hurting legibility/accessibility | Flatter data rows, contrast-checked tokens, focus rings, reduced motion, semantic text labels; tested with lint + a11y checks |
| Scope creep across 8 phases | Phase gates with explicit exit criteria; stretch items isolated in Phase 8 |

## 15. What is needed from the project owner

Nothing blocks Phases 0–6 (everything is local in Docker). Before Phase 7:

1. **OCI tenancy** — account with Always Free eligibility, chosen home region, and either console
   access or an API key; **never** share the account password; SSH public key only.
2. **GitHub** — authenticate `gh` locally (`gh auth login`) and push the reviewed commits; enable
   Actions. For deploy workflow, set repository secrets `OCI_HOST`, `OCI_USER`, `OCI_SSH_KEY`.
3. **Domain (optional)** — a domain with DNS control for Let's Encrypt TLS; otherwise an
   `sslip.io`/`nip.io` hostname is used.

## 16. Conventions

- **Commits**: Conventional Commits, one phase commit (or logical commits within a phase);
  **agent never pushes** — the owner reviews and pushes.
- **Code style**: constructor injection, no field injection, records for DTOs/value objects,
  final where practical, package-private visibility for tests where reasonable, no Lombok
  (explicit code compiles cleanly on JDK 26 and is easier to review).
- **Records/contracts**: shared wire types live only in `common-contracts`; service-specific DTOs
  stay in their service.
- **Errors**: domain errors as typed exceptions mapped centrally to RFC 9457 responses; never
  swallow exceptions silently; log at boundaries with context.
- **Docs**: every phase updates this file's checkboxes, `cloud.md` verification list, and
  `docs/` where relevant.
