-- InstanceGuard schema v1.
-- One database, three schemas expressing ownership (see docs/adr/0005-shared-database-ownership.md):
--   ingestion : instances, events (outbox)        -> written by ingestion-service
--   detector  : rules, problems, transitions,     -> detection data by detector-service,
--               processed_events                    lifecycle columns + transitions by problem-api
--   auth      : users                             -> problem-api only
-- This module is the only place DDL lives.

CREATE SCHEMA IF NOT EXISTS ingestion;
CREATE SCHEMA IF NOT EXISTS detector;
CREATE SCHEMA IF NOT EXISTS auth;

-- ═══════════════════════════════════════════════════════════════════════════════════════════════
-- auth
-- ═══════════════════════════════════════════════════════════════════════════════════════════════

CREATE TABLE auth.users (
    id            UUID         PRIMARY KEY,
    username      VARCHAR(64)  NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    role          VARCHAR(16)  NOT NULL,
    enabled       BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_login_at TIMESTAMPTZ,
    CONSTRAINT ux_users_username UNIQUE (username),
    CONSTRAINT ck_users_role CHECK (role IN ('ADMIN', 'VIEWER', 'AGENT')),
    CONSTRAINT ck_users_username_not_blank CHECK (length(btrim(username)) > 0)
);

-- ═══════════════════════════════════════════════════════════════════════════════════════════════
-- ingestion
-- ═══════════════════════════════════════════════════════════════════════════════════════════════

CREATE TABLE ingestion.instances (
    instance_id   VARCHAR(64)  PRIMARY KEY,
    hostname      VARCHAR(255) NOT NULL,
    region        VARCHAR(64)  NOT NULL,
    os            VARCHAR(128) NOT NULL,
    tags          JSONB        NOT NULL DEFAULT '{}'::jsonb,
    registered_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_seen_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_instances_id_slug CHECK (instance_id ~ '^[a-z0-9][a-z0-9-]{1,62}$'),
    CONSTRAINT ck_instances_tags_object CHECK (jsonb_typeof(tags) = 'object')
);

-- Events double as the transactional outbox: a row is inserted in the same transaction that
-- accepts the event, then published to RabbitMQ; the relay sweeps rows where published_at IS NULL.
CREATE TABLE ingestion.events (
    event_id         UUID         PRIMARY KEY,
    instance_id      VARCHAR(64)  NOT NULL,
    event_type       VARCHAR(32)  NOT NULL,
    schema_version   SMALLINT     NOT NULL,
    occurred_at      TIMESTAMPTZ  NOT NULL,
    received_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    -- Canonical JSON of the full validated SecurityEvent envelope, published verbatim by the relay.
    event            JSONB        NOT NULL,
    published_at     TIMESTAMPTZ,
    publish_attempts INTEGER      NOT NULL DEFAULT 0,
    CONSTRAINT fk_events_instance FOREIGN KEY (instance_id)
        REFERENCES ingestion.instances (instance_id),
    CONSTRAINT ck_events_schema_version CHECK (schema_version > 0),
    CONSTRAINT ck_events_publish_attempts CHECK (publish_attempts >= 0),
    CONSTRAINT ck_events_event_object CHECK (jsonb_typeof(event) = 'object')
);

-- Relay claim query: SELECT ... WHERE published_at IS NULL ORDER BY received_at FOR UPDATE SKIP LOCKED
CREATE INDEX ix_events_unpublished ON ingestion.events (received_at)
    WHERE published_at IS NULL;

CREATE INDEX ix_events_instance_occurred ON ingestion.events (instance_id, occurred_at DESC);

-- ═══════════════════════════════════════════════════════════════════════════════════════════════
-- detector
-- ═══════════════════════════════════════════════════════════════════════════════════════════════

-- Rule metadata and configuration. Rule logic lives in code (strategy pattern); this table carries
-- display text, default severity, and the enabled flag.
CREATE TABLE detector.rules (
    code             VARCHAR(64)  PRIMARY KEY,
    title            VARCHAR(160) NOT NULL,
    description      TEXT         NOT NULL,
    remediation      TEXT         NOT NULL,
    default_severity VARCHAR(16)  NOT NULL,
    enabled          BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_rules_severity CHECK (default_severity IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL'))
);

CREATE TABLE detector.problems (
    id               UUID         PRIMARY KEY,
    instance_id      VARCHAR(64)  NOT NULL,
    rule_code        VARCHAR(64)  NOT NULL,
    severity         VARCHAR(16)  NOT NULL,
    status           VARCHAR(16)  NOT NULL,
    dedupe_key       VARCHAR(160) NOT NULL,
    title            VARCHAR(255) NOT NULL,
    description      TEXT         NOT NULL,
    remediation      TEXT         NOT NULL,
    evidence         JSONB        NOT NULL DEFAULT '{}'::jsonb,
    occurrence_count INTEGER      NOT NULL DEFAULT 1,
    first_seen_at    TIMESTAMPTZ  NOT NULL,
    last_seen_at     TIMESTAMPTZ  NOT NULL,
    closed_at        TIMESTAMPTZ,
    closed_by        UUID,
    resolution_note  VARCHAR(1000),
    version          BIGINT       NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT fk_problems_rule FOREIGN KEY (rule_code) REFERENCES detector.rules (code),
    CONSTRAINT fk_problems_closed_by FOREIGN KEY (closed_by) REFERENCES auth.users (id),
    CONSTRAINT ck_problems_severity CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
    CONSTRAINT ck_problems_status CHECK (status IN ('OPEN', 'RESOLVED', 'DISMISSED')),
    CONSTRAINT ck_problems_occurrence CHECK (occurrence_count >= 1),
    CONSTRAINT ck_problems_seen_order CHECK (last_seen_at >= first_seen_at),
    CONSTRAINT ck_problems_evidence_object CHECK (jsonb_typeof(evidence) = 'object'),
    -- A problem that is no longer OPEN must record when it was closed.
    CONSTRAINT ck_problems_closed_iff_not_open CHECK ((status = 'OPEN') = (closed_at IS NULL))
);

-- Core invariant: at most one OPEN problem per (instance, rule, dedupe key), enforced by PostgreSQL.
CREATE UNIQUE INDEX ux_problems_open_dedupe
    ON detector.problems (instance_id, rule_code, dedupe_key)
    WHERE status = 'OPEN';

-- Read-path indexes for the dashboard's filters, sorting, and stats.
CREATE INDEX ix_problems_status_last_seen ON detector.problems (status, last_seen_at DESC, id);
CREATE INDEX ix_problems_instance_last_seen ON detector.problems (instance_id, last_seen_at DESC);
CREATE INDEX ix_problems_rule_code ON detector.problems (rule_code);
CREATE INDEX ix_problems_severity ON detector.problems (severity);

-- Audit trail of status changes made through problem-api.
CREATE TABLE detector.problem_transitions (
    id            BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    problem_id    UUID         NOT NULL,
    from_status   VARCHAR(16)  NOT NULL,
    to_status     VARCHAR(16)  NOT NULL,
    actor_user_id UUID,
    note          VARCHAR(1000),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT fk_transitions_problem FOREIGN KEY (problem_id)
        REFERENCES detector.problems (id) ON DELETE CASCADE,
    CONSTRAINT fk_transitions_actor FOREIGN KEY (actor_user_id) REFERENCES auth.users (id),
    CONSTRAINT ck_transitions_from CHECK (from_status IN ('OPEN', 'RESOLVED', 'DISMISSED')),
    CONSTRAINT ck_transitions_to CHECK (to_status IN ('OPEN', 'RESOLVED', 'DISMISSED')),
    CONSTRAINT ck_transitions_actual_change CHECK (from_status <> to_status)
);

CREATE INDEX ix_problem_transitions_problem ON detector.problem_transitions (problem_id, created_at);

-- Idempotency ledger: inserted in the same transaction as the problem writes. A duplicate delivery
-- fails to insert here (primary key conflict) and is acknowledged without re-evaluating rules.
CREATE TABLE detector.processed_events (
    event_id          UUID        PRIMARY KEY,
    event_type        VARCHAR(32) NOT NULL,
    problems_affected INTEGER     NOT NULL DEFAULT 0,
    processed_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_processed_events_affected CHECK (problems_affected >= 0)
);
