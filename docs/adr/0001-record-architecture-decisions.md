# ADR-0001: Record architecture decisions

## Status

Accepted — 2026-12-20

## Context

InstanceGuard is built incrementally over several phases. Decisions that shape the structure
(stack, persistence, messaging, schema ownership, security) need a short, durable record so a
reviewer can see *why* something was chosen, not only *what* was built.

## Decision

Keep lightweight Architecture Decision Records in `docs/adr/`, one Markdown file per decision,
numbered sequentially. Each record states status, context, decision, and consequences.

## Consequences

- Every non-obvious technical choice has a linkable rationale from `plan.md`.
- Superseding a decision means adding a new ADR that marks the old one "Superseded by ADR-NNNN".
