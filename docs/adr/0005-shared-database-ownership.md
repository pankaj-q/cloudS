# ADR-0005: One database, schema-per-service ownership, HTTP for cross-service reads

## Status

Accepted — 2026-12-20

## Context

Three services need data. Fully isolated databases (database-per-service) would mean either
duplicating data or building extra APIs for every read, and there is no need: the whole system
lives on one small VM. At the same time, an undifferentiated shared schema becomes a free-for-all
where any service writes any table.

## Decision

One PostgreSQL database `instanceguard`, with schemas expressing ownership:

| Schema | Tables | Writer(s) | Readers |
|---|---|---|---|
| `ingestion` | `instances`, `events` | ingestion-service | ingestion-service only |
| `detector` | `rules`, `problems`, `problem_transitions`, `processed_events` | detector-service (writes detection fields and inserts problems) and problem-api (only lifecycle columns: `status`, `resolved_at`, `resolved_by`, `resolution_note`, `version` on status change; inserts transitions) | detector-service, problem-api |
| `auth` | `users` | problem-api | problem-api only |

Rules:

- **DDL ownership is singular**: all schema changes live in `platform/db-migrations`. Services
  never run Flyway in production (`spring.flyway.enabled=false`) and validate mappings with
  `ddl-auto=validate` where JPA is used.
- **Two writers on `detector.problems` are a deliberate, bounded tradeoff.** Detector owns
  detection columns and inserts/updates occurrence data; problem-api owns lifecycle columns and
  uses optimistic locking (`version`) so a concurrent detection upsert and a status change cannot
  silently overwrite each other. The upsert only touches rows with `status = 'OPEN'`.
- **No cross-schema joins where a service boundary should be called.** problem-api never reads
  `ingestion` tables; it enriches a problem detail with instance metadata by calling
  ingestion's internal endpoint over HTTP (Resilience4j-protected). This is the service-to-service
  call exercised by the resilience requirements.

## Alternatives considered

- *Database per service*: cleaner isolation, but three containers and either data duplication or
  more HTTP endpoints for read models. Too heavy for this project's scope.
- *A single shared public schema*: fewer names, but no visible ownership boundaries; this template
  makes ownership explicit and greppable.
- *Move problem lifecycle into detector-service and have problem-api proxy everything*: would make
  problem-api nearly stateless, but then optimistic-lock ownership and JWT user storage still need
  a home; current split keeps the write surface small and documented.

## Consequences

- Migrations are shared infrastructure; a schema change is one migration file reviewed for its
  effect on both detector-service and problem-api.
- A future extraction to database-per-service is straightforward: `ingestion` and `auth` are
  already isolated, and problem-api's detector reads are all through one read repository.
