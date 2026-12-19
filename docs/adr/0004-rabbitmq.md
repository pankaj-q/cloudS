# ADR-0004: RabbitMQ between ingestion and detector

## Status

Accepted — 2026-12-20

## Context

Ingestion must decouple accepting an event from rule evaluation. Requirements: durable delivery,
retry on transient consumer failures, a dead-letter queue for poison messages, and modest
operational cost on a single Always Free VM (Ampere A1 shared with Postgres, three JVMs, and the
dashboard).

## Decision

Use **RabbitMQ 4.x** (management image) via Spring AMQP with:

- one durable topic exchange `instanceguard.events`; ingestion publishes with routing key
  `event.<type-lowercase>` (e.g. `event.port_scan`);
- one durable queue `detector.events`, bound with `event.#`, consumed with manual ack, prefetch 20
  and concurrency 3;
- `spring-retry` interceptor: 3 attempts, exponential backoff starting at 500 ms, for transient
  failures only; exhausted messages are republished by a `RepublishMessageRecoverer` to the dead
  letter exchange `instanceguard.dlx` → queue `detector.events.dlq` with failure headers;
- poison messages (deserialization/validation errors) are rejected without requeue and land in the
  DLQ immediately via `x-dead-letter-exchange`;
- publisher confirms + returns enabled on the ingestion side;
- delivery semantics are **at-least-once**; effective exactly-once is achieved by the detector's
  transactional `processed_events` idempotency check.

## Alternatives considered

- **Kafka (KRaft)**: stronger log semantics and replay, but a heavier JVM footprint and more
  operational surface (brokers, topics, partitions, consumer groups) than this workload needs.
  Replay is not a requirement; DLQ + manual replay script covers the rare need.
- **Postgres `LISTEN/NOTIFY` or polling**: no new component, but weak delivery guarantees,
  notification loss, and polling latency; not representative of queue-based event-driven design.
- **SQS / OCI Queue**: managed and cheap, but ties local dev to cloud and adds SDK complexity;
  portfolio goal is to demonstrate queue integration locally.

## Consequences

- `docker compose` needs one extra container; the management UI (`:15672`) is handy locally and
  never exposed in production.
- Single-node RabbitMQ is not highly available; acceptable for this project and documented.
- Consumers must be idempotent, which they are by design (see ADR-0005 and plan.md).
