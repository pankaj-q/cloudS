# InstanceGuard API Reference

Machine-readable contract: [`docs/openapi.yaml`](openapi.yaml) (OpenAPI 3.1). The spec is
hand-maintained because no springdoc release is published for Spring Boot 4; this document and the
YAML are updated in the same change as the controllers.

- **Base URL (local):** `http://localhost:8083`
- **Content type:** `application/json` for requests and responses; errors are
  `application/problem+json` (RFC 9457).
- **Auth:** `Authorization: Bearer <JWT>` (HS256) on every endpoint except `POST /api/v1/auth/login`
  and the actuator health/info/Prometheus endpoints.
- **Correlation:** send `X-Correlation-Id` (`[A-Za-z0-9._-]{1,64}`) or let the service generate
  one. It is echoed in the response header and included in error bodies as `traceId`.

## Authentication

### `POST /api/v1/auth/login` — public

```http
POST /api/v1/auth/login
Content-Type: application/json

{"username": "admin", "password": "<SEED_ADMIN_PASSWORD>"}
```

`200 OK`

```json
{
  "token": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...",
  "tokenType": "Bearer",
  "expiresAt": "2026-12-20T13:00:00Z",
  "username": "admin",
  "role": "ADMIN"
}
```

- Unknown username, wrong password, and disabled account all return the same
  `401 INVALID_CREDENTIALS` (`"Invalid username or password"`); a BCrypt comparison against a dummy
  hash runs for unknown usernames so timing does not reveal account existence.
- Request validation failures (blank fields, body over limits) return `400 VALIDATION_FAILED`.
- Seeded accounts (`ADMIN`, `VIEWER`, `AGENT`) are created on first start only when `auth.users`
  is empty, from `SEED_*_USERNAME` / `SEED_*_PASSWORD` (see `.env.example`). Passwords are stored
  as BCrypt hashes.

**JWT claims**

| Claim | Value |
|---|---|
| `iss` | `instanceguard` (`JWT_ISSUER`) |
| `sub` | username |
| `uid` | user UUID (used as `actor_user_id` on status changes) |
| `role` | `ADMIN`, `VIEWER`, or `AGENT` → mapped to `ROLE_<role>` |
| `iat`, `exp` | issued-at / expiry (`JWT_TTL`, default `PT1H` = 3600 s; JWT second precision) |

`problem-api` and `ingestion-service` share the HS256 key (`JWT_SECRET`, ≥ 32 bytes) and both
validate signature, expiry, issuer, `sub`, `uid` (UUID), and `role` (known enum). Tokens are
revocation-less bearer credentials; the SPA stores them in `sessionStorage` (documented tradeoff).
Hardening path: asymmetric issuer/verifier keys, httpOnly cookie/BFF, short TTL + refresh tokens.

### `GET /api/v1/auth/me` — any authenticated role

```json
{"id": "6f3c...", "username": "admin", "role": "ADMIN"}
```

Identity comes from the verified JWT claims. `AGENT` tokens are accepted here but rejected from
the problem and rule endpoints.

## Authorization matrix

| Endpoint | ADMIN | VIEWER | AGENT | Anonymous |
|---|---|---|---|---|
| `POST /api/v1/auth/login` | ✅ | ✅ | ✅ | ✅ |
| `GET /api/v1/auth/me` | ✅ | ✅ | ✅ | 401 |
| `GET /api/v1/problems` | ✅ | ✅ | 403 | 401 |
| `GET /api/v1/problems/{id}` | ✅ | ✅ | 403 | 401 |
| `GET /api/v1/problems/stats` | ✅ | ✅ | 403 | 401 |
| `GET /api/v1/rules` | ✅ | ✅ | 403 | 401 |
| `PATCH /api/v1/problems/{id}/status` | ✅ | 403 | 403 | 401 |

Rules are enforced twice: URL matchers in the stateless security filter chain and
`@PreAuthorize` on service methods. Unknown paths and unsupported methods require authentication;
an authenticated caller receives `404 NOT_FOUND` / `405 METHOD_NOT_ALLOWED` as problem+json.

## Problems

### `GET /api/v1/problems` — ADMIN, VIEWER

Paginated, filtered, sorted list. Only `detector.problems` joined with `detector.rules` (rule
title) is read; instance metadata is **not** looked up for list rows.

| Query parameter | Type / allowed values | Default | Notes |
|---|---|---|---|
| `status` | `OPEN`, `RESOLVED`, `DISMISSED` | – | exact match |
| `severity` | `LOW`, `MEDIUM`, `HIGH`, `CRITICAL` | – | exact match |
| `ruleCode` | one of the five `RuleCode` values | – | e.g. `SSH_BRUTE_FORCE` |
| `instanceId` | lowercase slug (`^[a-z0-9][a-z0-9-]{1,62}$`) | – | exact match |
| `q` | string, ≤ 200 chars | – | case-insensitive literal substring of `title` or `description` (`%`/`_` are not wildcards) |
| `from`, `to` | ISO-8601 instants, e.g. `2026-01-31T12:00:00Z` or with offset `+02:00` | – | inclusive bounds on `last_seen_at`; `to` must not be before `from` |
| `page` | integer ≥ 0 | `0` | zero-based; offsets beyond the result return an empty `items` |
| `size` | integer 1–100 | `20` | |
| `sort` | `lastSeenAt`, `firstSeenAt`, `severity`, `createdAt` optionally followed by `,asc` or `,desc` | `lastSeenAt,desc` | a bare field sorts descending; `severity` sorts by urgency rank `CRITICAL > HIGH > MEDIUM > LOW`; every sort is tie-broken by `id ASC` for stable pagination |

Blank optional parameters are treated as absent. Any unknown enum value, malformed instant,
out-of-range `page`/`size`, invalid `instanceId`, over-long `q`, or invalid `sort` returns
`400 VALIDATION_FAILED` with one `errors[]` entry per invalid parameter; all parameters are
validated together.

`200 OK`

```json
{
  "items": [
    {
      "id": "0b4e1a8e-4e44-4a6e-9d2a-53a44e2a9f10",
      "instanceId": "i-web-01",
      "ruleCode": "SSH_OPEN_TO_WORLD",
      "ruleTitle": "SSH open to the world",
      "severity": "CRITICAL",
      "status": "OPEN",
      "title": "SSH open to the world",
      "occurrenceCount": 3,
      "firstSeenAt": "2026-12-19T08:00:00Z",
      "lastSeenAt": "2026-12-20T09:12:00Z",
      "closedAt": null,
      "version": 0
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1,
  "totalPages": 1
}
```

`items` preserves the snapshot fields stored on the problem row; `ruleTitle` comes from the joined
rule catalogue. `totalPages` is `0` when the result is empty. `version` is the optimistic-locking
token required for status changes.

### `GET /api/v1/problems/{id}` — ADMIN, VIEWER

Returns the full detail, including the rule metadata copy stored on the problem (so later rule
catalogue edits do not rewrite history), the evidence snapshot as JSON, the audit timeline, and
instance enrichment.

`200 OK`

```json
{
  "id": "0b4e1a8e-4e44-4a6e-9d2a-53a44e2a9f10",
  "instanceId": "i-web-01",
  "ruleCode": "VULNERABLE_PACKAGE",
  "ruleTitle": "Vulnerable package installed",
  "severity": "HIGH",
  "status": "RESOLVED",
  "dedupeKey": "package:openssl",
  "title": "Vulnerable package installed",
  "description": "Installed openssl 3.0.1 is affected.",
  "remediation": "Upgrade the package to the latest patched version and restart dependent services as needed.",
  "evidence": {"package": "openssl", "installedVersion": "3.0.1", "cves": ["CVE-2026-0001"]},
  "occurrenceCount": 3,
  "firstSeenAt": "2026-12-19T08:00:00Z",
  "lastSeenAt": "2026-12-20T09:12:00Z",
  "closedAt": "2026-12-20T10:15:00Z",
  "closedById": "5a0c2d4e-...",
  "closedByUsername": "admin",
  "resolutionNote": "Patched and restarted service",
  "version": 1,
  "createdAt": "2026-12-19T08:00:01Z",
  "updatedAt": "2026-12-20T10:15:00Z",
  "instance": {
    "instanceId": "i-web-01",
    "hostname": "web-01",
    "region": "eu-frankfurt-1",
    "os": "Ubuntu 24.04",
    "tags": {"env": "prod"},
    "registeredAt": "2026-12-01T10:00:00Z",
    "lastSeenAt": "2026-12-20T09:55:00Z"
  },
  "instanceLookupDegraded": false,
  "transitions": [
    {
      "id": 12,
      "fromStatus": "OPEN",
      "toStatus": "RESOLVED",
      "actorId": "5a0c2d4e-...",
      "actorUsername": "admin",
      "note": "Patched and restarted service",
      "createdAt": "2026-12-20T10:15:00Z"
    }
  ]
}
```

- `transitions` is the chronological audit trail (`created_at ASC, id ASC`); `actorUsername` is
  resolved by joining `auth.users`.
- `closedById` / `closedByUsername` / `resolutionNote` / `closedAt` are `null` while `OPEN`.
- **Instance enrichment:** problem-api calls ingestion-service
  `GET /internal/v1/instances/{instanceId}` over the internal network, relaying the caller's
  `Authorization` header verbatim. It never blocks the detail response on failure:
  - instance registered → `instance` object, `instanceLookupDegraded: false`;
  - ingestion answers `404` → `instance: null`, `instanceLookupDegraded: false` (valid answer: the
    instance is not registered);
  - timeout, 5xx, other 4xx, or an open circuit → `instance: null`, `instanceLookupDegraded: true`.
    The detail still returns `200`; the dashboard renders a subtle "instance details unavailable"
    note.
- Errors: `404 PROBLEM_NOT_FOUND` for an unknown UUID, `400 VALIDATION_FAILED` for a malformed id.

### `PATCH /api/v1/problems/{id}/status` — **ADMIN only**

Applies a status transition with optimistic locking and records an audit-trail row in the same
transaction. Only `OPEN → RESOLVED` and `OPEN → DISMISSED` are allowed; `RESOLVED`/`DISMISSED` are
terminal and `OPEN` cannot be set through this endpoint. Only lifecycle columns (`status`,
`closed_at`, `closed_by`, `resolution_note`, `version`, `updated_at`) are modified; detection data
(severity, evidence, occurrence count, seen timestamps) is untouched.

```http
PATCH /api/v1/problems/0b4e1a8e-4e44-4a6e-9d2a-53a44e2a9f10/status
Authorization: Bearer <ADMIN token>
If-Match: "0"
Content-Type: application/json

{"status": "RESOLVED", "note": "Patched sshd config"}
```

- `If-Match` is **required** and must be the problem's current `version` in double quotes, e.g.
  `"0"`. The value is the `version` returned by the last detail response (or by the status change
  response).
- `note` is optional, trimmed, max 1000 characters; blank becomes `null`. It is stored as
  `resolutionNote` and copied to the transition row's `note`.
- `status` must be `RESOLVED` or `DISMISSED` (`@NotNull` and service validation; `OPEN` or unknown
  values are rejected with `400 VALIDATION_FAILED`).

`200 OK` — the updated problem detail (same shape as `GET /api/v1/problems/{id}`) with the new
`version` (incremented by one), `status`, `closedAt`, `closedById`, `closedByUsername`,
`resolutionNote`, and the new timeline entry appended.

**Semantics and errors**

| Condition | Response |
|---|---|
| missing `If-Match` header | `428 PRECONDITION_REQUIRED` |
| malformed `If-Match` (unquoted, weak `W/"…"`, non-numeric, negative) | `400 VALIDATION_FAILED` (`field: "If-Match"`) |
| invalid body / `status: OPEN` / unknown enum / note > 1000 chars | `400 VALIDATION_FAILED` with `errors[]` |
| unknown problem id (valid `If-Match`) | `404 PROBLEM_NOT_FOUND` |
| `If-Match` version differs from the stored `version` | `412 PRECONDITION_FAILED`, extension `currentVersion` = stored version — reload and retry |
| problem is not `OPEN` and version matches | `409 INVALID_TRANSITION` |
| caller is not `ADMIN` | `403 FORBIDDEN` (nothing is written) |

The conditional statement is
`UPDATE detector.problems SET status = …, closed_at = …, closed_by = …, resolution_note = …, version = version + 1, updated_at = … WHERE id = ? AND version = ? AND status = 'OPEN'`
followed by `INSERT INTO detector.problem_transitions (problem_id, from_status, to_status, actor_user_id, note, created_at)`.
If two admins race on the same version, exactly one succeeds and the other receives `412`.
Each committed change increments the counter `instanceguard.problem.status.changes{to="RESOLVED"|"DISMISSED"}`.

### `GET /api/v1/problems/stats` — ADMIN, VIEWER

Aggregates across all problems (all statuses; no filters). Every severity and status is always
present, including zeros, so the dashboard can render stable cards and a chart without missing-key
handling.

```json
{
  "total": 5,
  "byStatus": {"OPEN": 3, "RESOLVED": 1, "DISMISSED": 1},
  "bySeverity": [
    {"severity": "CRITICAL", "open": 1, "resolved": 1, "dismissed": 0, "total": 2},
    {"severity": "HIGH", "open": 1, "resolved": 0, "dismissed": 1, "total": 2},
    {"severity": "MEDIUM", "open": 0, "resolved": 0, "dismissed": 0, "total": 0},
    {"severity": "LOW", "open": 1, "resolved": 0, "dismissed": 0, "total": 1}
  ]
}
```

SQL: `GROUP BY severity` with `count(*) FILTER (WHERE status = 'OPEN'|'RESOLVED'|'DISMISSED')`.

### `GET /api/v1/rules` — ADMIN, VIEWER

Returns the rule catalogue (seeded by `V2__seed_rules.sql`), ordered by default severity urgency
then code. Used for labels and filter options.

```json
[
  {
    "code": "SSH_OPEN_TO_WORLD",
    "title": "SSH open to the world",
    "description": "The instance exposes SSH (port 22) to the entire internet (0.0.0.0/0 or ::/0).",
    "remediation": "Restrict port 22 to trusted CIDR ranges, or place SSH behind a bastion host or VPN. Disable password authentication.",
    "defaultSeverity": "CRITICAL",
    "enabled": true
  }
]
```

## Error contract

Every error is RFC 9457 `application/problem+json` with the standard members plus `code` and
`traceId` (the request correlation id). Validation failures add `errors[]`
(`{"field": "...", "message": "..."}`), sorted by field then message. `412` adds
`currentVersion`.

```json
{
  "type": "about:blank",
  "title": "Validation failed",
  "status": 400,
  "detail": "One or more request parameters are invalid",
  "instance": "/api/v1/problems",
  "code": "VALIDATION_FAILED",
  "traceId": "f0c9d5a1-2f7b-4f9d-9a1e-3f6d8e0a4b21",
  "errors": [
    {"field": "severity", "message": "must be one of [LOW, MEDIUM, HIGH, CRITICAL]"}
  ]
}
```

| HTTP | `code` | When |
|---|---|---|
| 400 | `VALIDATION_FAILED` | invalid query/path/body fields, malformed JSON, malformed `If-Match`, `status: OPEN` |
| 401 | `UNAUTHORIZED` | missing, malformed, expired, wrongly signed, or claim-invalid Bearer token (includes `WWW-Authenticate: Bearer`) |
| 401 | `INVALID_CREDENTIALS` | login failed; detail is always `"Invalid username or password"` |
| 403 | `FORBIDDEN` | authenticated identity lacks the required role (e.g. VIEWER/AGENT on PATCH) |
| 404 | `PROBLEM_NOT_FOUND` | unknown problem UUID on detail or status change |
| 404 | `NOT_FOUND` | no endpoint for the path |
| 405 | `METHOD_NOT_ALLOWED` | unsupported HTTP method for a known path |
| 409 | `INVALID_TRANSITION` | status change on a problem that is not `OPEN` |
| 412 | `PRECONDITION_FAILED` | `If-Match` does not match the stored `version` (extension `currentVersion`) |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | request body is not `application/json` |
| 428 | `PRECONDITION_REQUIRED` | `PATCH …/status` without `If-Match` |
| 500 | `INTERNAL_ERROR` | unexpected failure; stack trace is logged server-side and never returned |

Security filter-chain 401/403 responses use the same writer/factory, so they carry `code`,
`traceId`, `instance`, and the correlation header too.

## Instance lookup resilience

`InstanceClient` (Spring `RestClient`, JDK `HttpURLConnection` request factory):

| Setting (`app.ingestion.*`) | Default | Behaviour |
|---|---|---|
| `connect-timeout` / `read-timeout` | `1s` / `2s` | hard socket timeouts on every attempt |
| `retry-max-attempts` | `3` | total attempts including the first |
| `retry-wait-duration`, `retry-multiplier`, `retry-jitter-factor` | `200ms`, `2.0`, `0.2` | exponential random backoff (≈200 ms, 400 ms) |
| `circuit-breaker-sliding-window-size`, `-minimum-calls` | `10`, `10` | count-based window |
| `circuit-breaker-failure-rate-threshold` | `50` | opens at ≥ 50% failures |
| `circuit-breaker-open-duration` | `10s` | time in `OPEN` before half-open probes |
| `circuit-breaker-half-open-calls` | `3` | successful probes required to close |

- **Retried:** I/O errors/timeouts (`ResourceAccessException`) and 5xx (`HttpServerErrorException`).
  **Never retried:** 4xx responses.
- The circuit breaker wraps the retry as one logical lookup, so one call counts once in the
  window; 4xx responses are ignored by the breaker (counted as success, never trip it).
- Open circuit short-circuits immediately to the degraded fallback without HTTP calls.
- Timer `instanceguard.instance.lookup{outcome="success"|"fallback"}` records every lookup.

## Observability

| Endpoint | Auth | Purpose |
|---|---|---|
| `GET /actuator/health/liveness` | public (internal network in prod) | process liveness (`livenessState`, `ping`) |
| `GET /actuator/health/readiness` | public | `readinessState` + `db` (ingestion is not a readiness dependency: enrichment degrades gracefully) |
| `GET /actuator/info` | public | build info |
| `GET /actuator/prometheus` | public | Micrometer Prometheus scrape |

Metrics exported by problem-api:

| Metric | Type | Tags |
|---|---|---|
| `instanceguard.problem.status.changes` | counter | `to=RESOLVED\|DISMISSED` |
| `instanceguard.instance.lookup` | timer | `outcome=success\|fallback` |
| `resilience4j.circuitbreaker.*` | gauge/counter | bound via `TaggedCircuitBreakerMetrics` |
| `resilience4j.retry.*` | counter | bound via `TaggedRetryMetrics` |

Logs use the shared pattern with `[%X{correlationId}]`; login and status changes log user id /
problem id, never passwords, tokens, or raw request bodies. Timestamps are UTC ISO-8601 instants.

## Local walkthrough (curl)

```bash
# 1. Login (requires .env values sourced or the same environment for spring-boot:run)
ADMIN_TOKEN=$(curl -s http://localhost:8083/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"admin\",\"password\":\"$SEED_ADMIN_PASSWORD\"}" | jq -r .token)
VIEWER_TOKEN=$(curl -s http://localhost:8083/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"viewer\",\"password\":\"$SEED_VIEWER_PASSWORD\"}" | jq -r .token)

# 2. Browse, filter, paginate (URL-synced dashboard query shape)
curl -s 'http://localhost:8083/api/v1/problems?status=OPEN&severity=HIGH&page=0&size=20&sort=lastSeenAt,desc' \
  -H "Authorization: Bearer $VIEWER_TOKEN"

# 3. Dashboard cards/chart data and rule catalogue
curl -s http://localhost:8083/api/v1/problems/stats -H "Authorization: Bearer $VIEWER_TOKEN"
curl -s http://localhost:8083/api/v1/rules -H "Authorization: Bearer $VIEWER_TOKEN"

# 4. Detail (enriched instance; degraded when ingestion is unreachable)
curl -s http://localhost:8083/api/v1/problems/$PROBLEM_ID -H "Authorization: Bearer $VIEWER_TOKEN"

# 5. Resolve with optimistic locking (version from the detail response, quoted)
curl -s -X PATCH http://localhost:8083/api/v1/problems/$PROBLEM_ID/status \
  -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H 'Content-Type: application/json' -H 'If-Match: "0"' \
  -d '{"status":"RESOLVED","note":"Patched sshd config"}'

# 6. Reusing If-Match: "0" now returns 412 PRECONDITION_FAILED with currentVersion; VIEWER gets 403
curl -si -X PATCH http://localhost:8083/api/v1/problems/$PROBLEM_ID/status \
  -H "Authorization: Bearer $VIEWER_TOKEN" \
  -H 'Content-Type: application/json' -H 'If-Match: "1"' \
  -d '{"status":"DISMISSED"}'
```

To observe the fallback locally, stop ingestion-service, keep hitting the detail endpoint as
VIEWER/ADMIN: the second request after failures trips the breaker after 10 failed calls (default
window) and subsequent details return immediately with `"instance": null,
"instanceLookupDegraded": true`; restart ingestion and wait 10 s for half-open probes to close the
circuit, or raise the retry/breaker limits via `app.ingestion.*` properties.
