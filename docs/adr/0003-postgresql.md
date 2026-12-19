# ADR-0003: PostgreSQL for persistence

## Status

Accepted — 2026-12-20

## Context

InstanceGuard stores instances, raw events, detector rules, problems, problem status transitions,
and users. Core invariants are relational and must hold under concurrent detector consumers:

- at most **one OPEN problem** per `(instance, rule, dedupe key)`;
- each event is processed **exactly once** in effect;
- a problem write and its idempotency marker commit or roll back **together**;
- the dashboard needs filtered, paginated, joined reads and severity aggregates;
- event payloads are typed today but will evolve.

## Decision

Use **PostgreSQL 17** (container image, Flyway-managed), with one database `instanceguard` and
schema-per-service ownership (see ADR-0005). Features relied upon:

- **Partial unique index** on `detector.problems (instance_id, rule_code, dedupe_key) WHERE status = 'OPEN'`
  so the database itself forbids duplicate open problems.
- **`INSERT ... ON CONFLICT DO UPDATE / DO NOTHING RETURNING`** for idempotent writes and the
  upsert that increments `occurrence_count` on a still-open problem.
- **JSONB** for the raw event envelope/payload, queryable and indexable (GIN).
- **`SELECT ... FOR UPDATE SKIP LOCKED`** in the ingestion outbox relay.
- **SQL joins, `FILTER (WHERE ...)` aggregates** for the problem read side and stats endpoint.
- **ACID transactions** spanning `processed_events` and problem writes.

## Alternatives considered

| | PostgreSQL | MySQL 8 | MongoDB |
|---|---|---|---|
| Partial unique index | Native | Not supported; needs a surrogate column workaround | Supported |
| Conditional upsert | `ON CONFLICT ... WHERE` | `ON DUPLICATE KEY UPDATE` only | Application-level |
| Semi-structured payloads + relational data in one row/tx | JSONB + SQL | JSON (weaker) | Document-native, relational joins weak |
| Read joins / aggregates | Rich | Rich | `$lookup` / pipelines, heavier |
| Lock-free job claim | `SKIP LOCKED` | Limited | Different model |
| Spring stack fit | JPA/JdbcClient/Flyway/Testcontainers | Same | Different persistence stack |

MySQL is a reasonable default for simpler CRUD but forces schema workarounds for our central
invariant. MongoDB moves uniqueness, foreign keys, and multi-record consistency into application
code — precisely where concurrent consumers can break them — and weakens the reporting queries.
The flexible part of the domain (event payloads) is handled by JSONB + sealed payload types, so a
document store is not justified.

## Consequences

- Self-hosted Postgres container on the same Always Free OCI VM (OCI has no free managed Postgres).
- Flyway SQL is authored for PostgreSQL dialect.
- Tests use real PostgreSQL through Testcontainers.
