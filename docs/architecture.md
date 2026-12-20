# Architecture & Data Model

Companion to [plan.md](../plan.md) and [ADR-0005](../adr/0005-shared-database-ownership.md).
All DDL is in [`platform/db-migrations/src/main/resources/db/migration/`](../platform/db-migrations/src/main/resources/db/migration).

## Schema ownership

One PostgreSQL 17 database (`instanceguard`), three schemas:

| Schema | Tables | Writer(s) | Readers |
|---|---|---|---|
| `auth` | `users` | problem-api | problem-api |
| `ingestion` | `instances`, `events` | ingestion-service | ingestion-service |
| `detector` | `rules`, `problems`, `problem_transitions`, `processed_events` | detector-service (detection data, inserts/upserts), problem-api (lifecycle columns + transitions) | detector-service, problem-api |

- DDL is owned by `platform/db-migrations` only and applied by the compose `migrate` job (or
  Flyway in tests). Services run with Flyway disabled and use `JdbcClient` explicit SQL; there is
  no JPA/Hibernate mapping validation.
- problem-api never reads `ingestion` tables. Instance metadata on the problem detail page is
  fetched from ingestion over HTTP (`GET /internal/v1/instances/{id}`), wrapped in Resilience4j.
- The only table with two writers is `detector.problems`, split by column group:
  - **detector-service** writes/refreshes detection data (`severity`, `title`, `description`,
    `remediation`, `evidence`, `occurrence_count`, `first_seen_at`, `last_seen_at`) and inserts
    new OPEN rows.
  - **problem-api** writes lifecycle data (`status`, `closed_at`, `closed_by`, `resolution_note`,
    `version`) and inserts `problem_transitions` rows.
  - Optimistic locking (`version`) + the `status = 'OPEN'` predicate on the upsert prevent one
    writer from silently clobbering the other.

## ERD

```mermaid
erDiagram
    auth_users ||--o{ detector_problems : "closed_by"
    auth_users ||--o{ detector_problem_transitions : "actor_user_id"
    ingestion_instances ||--o{ ingestion_events : "instance_id"
    detector_rules ||--o{ detector_problems : "rule_code"

    auth_users {
        uuid id PK
        varchar username UK
        varchar password_hash
        varchar role "ADMIN | VIEWER | AGENT"
        boolean enabled
        timestamptz created_at
        timestamptz last_login_at
    }

    ingestion_instances {
        varchar instance_id PK
        varchar hostname
        varchar region
        varchar os
        jsonb tags
        timestamptz registered_at
        timestamptz last_seen_at
    }

    ingestion_events {
        uuid event_id PK
        varchar instance_id FK
        varchar event_type
        smallint schema_version
        timestamptz occurred_at
        timestamptz received_at
        jsonb event "full validated SecurityEvent JSON"
        timestamptz published_at "NULL = awaiting relay"
        int publish_attempts
    }

    detector_rules {
        varchar code PK
        varchar title
        text description
        text remediation
        varchar default_severity
        boolean enabled
    }

    detector_problems {
        uuid id PK
        varchar instance_id
        varchar rule_code FK
        varchar severity
        varchar status "OPEN | RESOLVED | DISMISSED"
        varchar dedupe_key
        varchar title
        text description
        text remediation
        jsonb evidence
        int occurrence_count
        timestamptz first_seen_at
        timestamptz last_seen_at
        timestamptz closed_at
        uuid closed_by FK
        varchar resolution_note
        bigint version "optimistic lock"
    }

    detector_problem_transitions {
        bigint id PK
        uuid problem_id FK
        varchar from_status
        varchar to_status
        uuid actor_user_id FK
        varchar note
        timestamptz created_at
    }

    detector_processed_events {
        uuid event_id PK
        varchar event_type
        int problems_affected
        timestamptz processed_at
    }
```

## Invariants enforced by the database

| Invariant | Mechanism |
|---|---|
| At most one OPEN problem per `(instance_id, rule_code, dedupe_key)` | Partial unique index `ux_problems_open_dedupe ... WHERE status = 'OPEN'` |
| Closed problems can recur with the same dedupe key | Closed rows fall outside the partial index |
| A non-OPEN problem has `closed_at` set; an OPEN one has it NULL | `CHECK ((status = 'OPEN') = (closed_at IS NULL))` |
| `last_seen_at >= first_seen_at`, `occurrence_count >= 1` | Check constraints |
| Enumerations stay valid (`role`, `severity`, `status`, …) | Check constraints on every enum column |
| A transition always changes status | `CHECK (from_status <> to_status)` |
| Events belong to a registered instance | `FOREIGN KEY events.instance_id → instances.instance_id` |
| Problems reference known rules and users | Foreign keys to `detector.rules(code)` and `auth.users(id)` |
| Instance ids in the database follow the same slug as the event contract | `CHECK (instance_id ~ '^[a-z0-9][a-z0-9-]{1,62}$')` |

## Key SQL patterns

**Detector upsert** — creates an OPEN problem or refreshes the existing OPEN one. The conflict
target matches the partial index predicate:

```sql
INSERT INTO detector.problems
    (id, instance_id, rule_code, severity, status, dedupe_key, title, description, remediation,
     evidence, occurrence_count, first_seen_at, last_seen_at)
VALUES (?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?::jsonb, 1, ?, ?)
ON CONFLICT (instance_id, rule_code, dedupe_key) WHERE status = 'OPEN'
DO UPDATE SET
    severity         = EXCLUDED.severity,
    title            = EXCLUDED.title,
    description      = EXCLUDED.description,
    remediation      = EXCLUDED.remediation,
    evidence         = EXCLUDED.evidence,
    occurrence_count = detector.problems.occurrence_count + 1,
    last_seen_at     = GREATEST(detector.problems.last_seen_at, EXCLUDED.last_seen_at),
    updated_at       = now()
RETURNING id, version, (xmax = 0) AS inserted;
```

`xmax = 0` distinguishes an insert from an update in the returned row.

**Outbox relay claim** — batches of unpublished events without blocking concurrent relays:

```sql
SELECT event_id, instance_id, event_type, schema_version, occurred_at, event::text AS event_json
FROM ingestion.events
WHERE published_at IS NULL
ORDER BY received_at
LIMIT ?
FOR UPDATE SKIP LOCKED;
```

**Dashboard list** — joined rule metadata with dynamic filters (all values bound, sort column
allow-listed in Java):

```sql
SELECT p.id, p.title, p.rule_code, p.severity, p.status, p.instance_id, p.occurrence_count,
       p.first_seen_at, p.last_seen_at, p.version, r.title AS rule_title
FROM detector.problems p
JOIN detector.rules r ON r.code = p.rule_code
WHERE (:status IS NULL OR p.status = :status)
  AND (:severity IS NULL OR p.severity = :severity)
  AND (:ruleCode IS NULL OR p.rule_code = :ruleCode)
  AND (:instanceId IS NULL OR p.instance_id = :instanceId)
ORDER BY p.last_seen_at DESC, p.id DESC
LIMIT :limit OFFSET :offset;
```

**Severity × status stats** — one pass with filtered aggregates:

```sql
SELECT severity,
       COUNT(*) FILTER (WHERE status = 'OPEN')      AS open,
       COUNT(*) FILTER (WHERE status = 'RESOLVED')  AS resolved,
       COUNT(*) FILTER (WHERE status = 'DISMISSED') AS dismissed
FROM detector.problems
GROUP BY severity;
```

## Transaction boundaries

| Operation | Single PostgreSQL transaction |
|---|---|
| Accept event (ingestion) | `INSERT ingestion.events ... ON CONFLICT (event_id) DO NOTHING` |
| Process event (detector) | `INSERT processed_events ... ON CONFLICT DO NOTHING` + all rule problem upserts |
| Status change (problem-api) | `UPDATE problems SET status, closed_at, closed_by, resolution_note, version = version + 1 WHERE id = ? AND version = ? AND status = 'OPEN'` + `INSERT problem_transitions` |
| Relay publish (ingestion) | Claim rows with `FOR UPDATE SKIP LOCKED`, publish with confirms, set `published_at` |

## Index catalogue

| Index | Table | Serves |
|---|---|---|
| `ux_problems_open_dedupe` (partial unique) | `detector.problems` | Dedupe invariant + `ON CONFLICT` upsert |
| `ix_problems_status_last_seen` | `detector.problems` | Default list (`status` filter, `last_seen_at DESC, id` pagination) |
| `ix_problems_instance_last_seen` | `detector.problems` | Instance filter / instance history |
| `ix_problems_rule_code`, `ix_problems_severity` | `detector.problems` | Rule and severity filters |
| `ix_problem_transitions_problem` | `detector.problem_transitions` | Detail timeline |
| `ix_events_unpublished` (partial) | `ingestion.events` | Outbox relay sweep |
| `ix_events_instance_occurred` | `ingestion.events` | Instance event history |
| `ux_users_username` | `auth.users` | Login lookup |
