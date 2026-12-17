---
status: accepted
date: 2026-11-10
decision-makers: Kanishk Gupta
---

# Schema preparation before development startup

## Context and Problem Statement

A Java server that owns a schema needs that schema migrated and its jOOQ
classes compiled before it can start.
[ADR 0007](0007-per-service-database-schemas.md) defines the tasks that prepare
them. jOOQ produces Java source, so generation must finish before compilation
and before the Spring Boot main class starts.

How does a developer start a service with one command, after a fresh checkout,
a clean or a migration change? Existing tables and data must be preserved, and
ordinary builds must work without a live database once the generated sources
have been prepared.

## Considered Options

- Run Flyway and jOOQ from a Spring application startup callback.
- Make every compilation depend on database preparation.
- Connect Gradle development startup to the schema preparation tasks.

## Decision Outcome

Chosen option: "Connect Gradle development startup to the schema preparation
tasks", through the server convention plugin
([ADR 0006](0006-layered-convention-plugins.md)).

- A startup callback runs too late. The application is already compiled, so it
  cannot compile a changed jOOQ model into itself.
- Preparation in every compilation would make ordinary builds need a live
  database.

### Startup lifecycle

A server identifies its schema module by declaring it as a project dependency,
which it needs anyway to compile against the generated jOOQ model:

```groovy
dependencies {
    implementation project(':services:catalog:schema')
}
```

- The server convention makes `bootRun` depend on the `prepareSchema` task of
  every project dependency that applies `service-schema-conventions`. A new
  service needs no other setting for this.
- It reads the dependencies that the server itself declares, not transitive
  ones.
- It makes Gradle configure each of those projects first, so the result does
  not depend on the configuration order or on configure-on-demand.
- Gradle runs each `prepareSchema` task once per invocation, however many
  servers it starts.
- A server without a schema dependency starts without database tasks.
- Preparing one service does not prepare the schemas of other services.

The steps run in this order, even when Gradle runs tasks in parallel:

```text
validate connection settings
  -> validate the migration history and apply pending migrations
  -> check the required tables
  -> generate the jOOQ sources
  -> verify the generated sources and compile
  -> bootRun
  -> Spring Boot main class
```

A failed step stops the ones after it, so the service does not start.

`mise run catalog:dev`
([ADR 0010](0010-centralized-development-workflow.md)) runs the catalog
server's `bootRun` with `--no-configuration-cache`, which the database tasks
need (ADR 0007). The
[catalog development workflow](../development.md#catalog-service) has the setup
and launch commands. `catalog:prepare` runs the preparation without starting
the service.

### Preserving the database

Flyway fills an empty schema through the versioned migrations. On later starts
it applies only pending migrations. Startup never drops or recreates a table,
truncates data or replays an applied migration.

Flyway compares migration versions and checksums. It does not notice a table
that someone deleted by hand. So the schema module lists the base tables it
requires in `requiredTables`, and `verifySchemaTables` looks for them with
read-only `information_schema` queries, after `flywayMigrate` and before
`generateJooq`. A missing table is an error, and nothing tries to recreate it.

A schema that already has tables but no valid Flyway history also fails. It is
not baselined silently. ADR 0007 has the Flyway settings that enforce this.

### Launches that do not prepare

Starting the main class directly from an IDE, or running a packaged JAR, does
not run these Gradle tasks. Such a launch needs a prepared database and
compiled generated classes. For automatic preparation, configure the IDE to
use the Gradle launcher.

Migration in production is a separate deployment decision.

### Consequences

- Good, because one development command prepares and starts the service.
- Good, because existing data is preserved, and the migration and runtime
  credentials stay separate.
- Good, because ordinary builds do not depend on a live database.
- Bad, because development startup needs migration credentials and a reachable
  database, and does not support the configuration cache.
- Bad, because an IDE main-class launch or a packaged JAR does not prepare the
  schema as the Gradle launcher does.

## More Information

- [Issue 102](https://github.com/zeachcakes/eclipse-bot-v3/issues/102)
