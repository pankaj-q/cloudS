# InstanceGuard

A mini Cloud Guard for compute instances: simulated agents stream security signals (open ports,
SSH brute-force attempts, vulnerable packages, insecure SSH config) into an ingestion API; a
detector turns them into problems; a React dashboard lets the security team filter, chart, and
resolve them.

![status](https://img.shields.io/badge/status-phase%204%20of%208-blue) ![java](https://img.shields.io/badge/Java-21-orange) ![spring](https://img.shields.io/badge/Spring%20Boot-4.1.4-brightgreen) ![postgres](https://img.shields.io/badge/PostgreSQL-17-blue) ![rabbitmq](https://img.shields.io/badge/RabbitMQ-4-orange)

> These badges are static text; CI badges are added in Phase 7 once GitHub Actions is running.

## Architecture

```mermaid
flowchart LR
    SIM[Simulator / Agent] -->|PUT instance, POST events<br/>JWT role AGENT| ING[ingestion-service]
    ING -->|outbox relay + confirms| MQ[(RabbitMQ)]
    MQ -->|manual ack, retry| DET[detector-service]
    MQ -.->|poison / exhausted retries| DLQ[(Dead-letter queue)]
    DET -->|idempotent tx, upsert| DB[(PostgreSQL 17)]
    UI[React dashboard] -->|JWT ADMIN / VIEWER| GW[nginx gateway]
    GW --> API[problem-api]
    API -->|joins, optimistic lock| DB
    API -->|RestClient + Resilience4j<br/>retry, circuit breaker, fallback| ING
```

- **ingestion-service** — validates events against a versioned contract, stores them in an outbox
  table, and publishes to RabbitMQ with confirms. Also serves an internal instance lookup.
- **detector-service** — consumes events with manual acknowledgements, deduplicates by `eventId`
  in the same transaction as problem writes, applies five strategy-pattern rules, upserts problems,
  and dead-letters poison or repeatedly failing messages.
- **problem-api** — JWT issuer and REST API: paginated/filtered problems with SQL joins, problem
  detail with instance enrichment behind a Resilience4j circuit breaker, stats for the dashboard,
  and role-checked status transitions with optimistic locking.
- **dashboard** — React + TypeScript SPA with a claymorphism design system, TanStack Query caching,
  severity chart, filterable table, and detail page.
- **PostgreSQL** — one database, schema-per-service ownership (`ingestion`, `detector`, `auth`),
  Flyway-managed with partial unique indexes, JSONB evidence, and real join queries.

## Tech stack

Java 21 · Spring Boot 4.1.4 · Spring Security 7 (JWT) · Spring AMQP / RabbitMQ 4 · PostgreSQL 17 /
Flyway · Resilience4j 2.4 · Micrometer + Prometheus + Grafana (optional) · React 19 + TypeScript +
Vite + Tailwind CSS 4 + TanStack Query + Recharts · Testcontainers · Docker Compose · GitHub
Actions · OCI Always Free.

## Repository layout

```
shared/common-contracts/      SecurityEvent v1 contract, enums, JWT constants + contract tests
platform/db-migrations/       Flyway SQL, single source of truth for the schema
services/ingestion-service/   Spring Boot ingestion API + outbox relay
services/detector-service/    RabbitMQ consumer + rule engine + problem persistence
services/problem-api/         Auth + problem REST API + instance enrichment
dashboard/                    React + TypeScript dashboard (Phase 5)
simulator/                    Python scenario driver (Phase 6)
deploy/oci/                   OCI Always Free deployment assets (Phase 7)
docs/                         ADRs, architecture notes, API reference
```

## Documentation

| Document | What's inside |
|---|---|
| [plan.md](plan.md) | Full implementation plan: architecture, data model, rules, APIs, reliability, claymorphism design system, testing, phases 0–8, risks |
| [cloud.md](cloud.md) | Local installation, phase-by-phase verification commands, OCI Always Free provisioning, deployment and operations runbook |
| [docs/adr/](docs/adr/) | Architecture Decision Records (backend stack, PostgreSQL, RabbitMQ, schema ownership) |
| [docs/architecture.md](docs/architecture.md) | ERD and data-flow details (added in Phase 1) |
| [docs/api.md](docs/api.md) | Endpoint reference and error contract (added in Phase 2+) |

## Current status

| Phase | Scope | Status |
|---|---|---|
| 0 | Repo skeleton, Maven wrapper, parent POM, shared event contracts, docs, ADRs | ✅ Complete |
| 1 | Compose dev infra, Flyway schema, migration tests | ⏳ Next |
| 2 | Ingestion service (validation, idempotency, outbox, RabbitMQ) | Pending |
| 3 | Detector service (rules, sliding window, DLQ, upserts) | Pending |
| 4 | Problem API, JWT roles, Resilience4j | Pending |
| 5 | React dashboard (claymorphism) | Pending |
| 6 | Simulator, full Compose stack, observability | Pending |
| 7 | GitHub Actions, OCI deployment, final docs | Pending |
| 8 | Optional stretch goals | Optional |

## Getting started

Requires JDK 21+ and Docker; Maven is provided by the wrapper. See [cloud.md](cloud.md) for
prerequisites and per-phase commands.

```bash
./mvnw -B verify     # builds all modules and runs the contract tests
```

Full local stack (`make up && make demo`) becomes available in Phase 6; cloud deployment
instructions are in [cloud.md](cloud.md).

## Design decisions at a glance

- **PostgreSQL over MySQL/MongoDB** — partial unique index for "one OPEN problem per
  instance/rule/dedupe key", conditional upserts, JSONB, `SKIP LOCKED` outbox relay, real joins
  ([ADR-0003](docs/adr/0003-postgresql.md)).
- **RabbitMQ over Kafka** — native DLQ and per-message ack with a much smaller footprint on a free
  VM ([ADR-0004](docs/adr/0004-rabbitmq.md)).
- **At-least-once delivery + idempotent consumers** — `eventId` dedupe at ingestion and in the
  detector's transaction; a database-enforced guarantee against duplicate open problems.
- **One database, schema-per-service ownership** — clear boundaries without the operational cost
  of three databases ([ADR-0005](docs/adr/0005-shared-database-ownership.md)).
- **Claymorphism with guardrails** — soft pastel clay surfaces on cards, controls, chart, and
  dialogs; flatter, high-contrast rows for dense problem data; accessible focus and motion rules.
