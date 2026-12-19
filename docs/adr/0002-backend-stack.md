# ADR-0002: Backend stack — Spring Boot 4.1 on Java 21, Maven multi-module

## Status

Accepted — 2026-12-20

## Context

Three small Spring Boot services share wire contracts (security events, problem enums, JWT claim
names) and are built, tested, and containerised together. The local machine has JDK 26 and no
system Maven; CI and production images should run a predictable JDK.

## Decision

- **Spring Boot 4.1.4** (current stable line, verified on Maven Central), parent POM inherits
  dependency and plugin management (Spring Framework 7, Spring Security 7, Jackson 3, JUnit 6,
  Flyway 12.4, Testcontainers 2.0).
- **Java 21 target** (`<java.version>21</java.version>`). JDK 26 compiles with `--release 21`; the
  Docker runtime uses `eclipse-temurin:21-jre`.
- **Maven wrapper** (`./mvnw`, Maven 3.9.16, script-only distribution) committed to the repo so no
  global Maven install is needed. `maven-enforcer-plugin` requires Java ≥ 21 and Maven ≥ 3.9.
- **One reactor** with modules:
  - `shared/common-contracts` — event contract, enums, JWT constants (no Spring dependency)
  - `platform/db-migrations` — Flyway SQL, one source of truth for the schema
  - `services/ingestion-service`, `services/detector-service`, `services/problem-api`

## Alternatives considered

- *Gradle*: fine, but Maven's declarative POM with Spring Boot's parent is simpler for a
  multi-module Spring portfolio project and universally readable.
- *Three independent Maven builds*: duplicates parent configuration and makes shared contract
  changes a multi-repo dance. The cost (shared release version) is negligible at this size.
- *Spring Boot 3.5*: out of OSS support by now; Boot 4.1 is the maintained line.

## Consequences

- `./mvnw verify` builds and tests everything in one reactor.
- Shared contract changes are atomic across services.
- Spring Boot 4 APIs (Jackson 3 `tools.jackson.*`, JUnit 6, Security 7 DSL) must be used; code
  copied from Boot 3 examples needs adaptation.
