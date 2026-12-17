---
status: accepted
date: 2026-12-18
decision-makers: Kanishk Gupta
---

# Java testing and code-quality gates

## Context and Problem Statement

The Java build already compiles with Error Prone, NullAway (JSpecify) and
`-Werror`, and runs Jupiter and AssertJ unit tests
([ADR 0006](0006-layered-convention-plugins.md)). Ordinary builds and unit
tests never touch a database ([ADR 0007](0007-per-service-database-schemas.md)).

The guild service needs more. SR-TEST of the
[guild service rules](../design/guild-service-rules.md) moves most of the 586
historical SQL checks into Java tests. Everything that relies on locks,
constraints, grants or concurrent workers, such as the two-connection
acceptance cases of SR-CTX-03, must run against a disposable database as its
own task and CI step. The architecture rules of
[ADR 0013](0013-domain-driven-design-with-command-handlers.md) need automatic
enforcement, and the Java code needs one agreed format.

Which test layers do the Java modules have, where do the database tests get
their database, how much coverage is required, and what formats the code?

## Considered Options

- Database tests against PostgreSQL started by Testcontainers.
- Database tests against the local Compose database through a mise task.
- Both: Testcontainers by default, with a local option to use an existing
  database.
- Formatters: palantir-java-format, google-java-format, or none.
- Coverage: a report only, a threshold on core code, or a threshold plus
  mutation testing.

## Decision Outcome

### Test layers

| Layer | Runs in | Covers |
| --- | --- | --- |
| Unit | `test`, part of `check` | Policies, value objects, aggregates and handlers with fake ports; no database and no full Spring context |
| Architecture | `test`, part of `check` | ArchUnit rules for layers, contexts and the pure core (ADR 0013) |
| Database | Separate source set and task, its own CI step | Repositories, locks, constraint translation, grants, idempotency and concurrent workers |

- Database tests start PostgreSQL 18 with Testcontainers, at the image of
  `compose.yaml`. They apply the service's Flyway migrations as the migration
  role and run the code under test as the application role, so a missing
  grant fails the test.
- For speed, a developer can point the database task at an existing PostgreSQL
  server instead. It must use a disposable database created for the run, never
  the development database.
- `check` and `build` never depend on the database task, so ordinary builds
  need neither Docker nor a database.
- Concurrency acceptance cases use two connections on separate threads and
  assert that both transactions finish without a lock cycle, duplicate
  decision or duplicate notice.
- Test names and display names cite the rule and requirement IDs they prove,
  such as `SR-ACC-09` and `LINK-002`.

### Coverage

- JaCoCo reports coverage for every Java module.
- `check` enforces a coverage threshold on domain and application code only.
  Adapters and generated jOOQ sources are excluded, because database tests and
  generated code would distort the figure.
- The threshold value is open. Set it when the first guild workstream lands,
  from the coverage the code actually reaches.

### Formatting

- Spotless with palantir-java-format formats all handwritten Java. Generated
  sources are excluded.
- `spotlessCheck` runs in `check`, so CI fails on unformatted code. A
  pre-commit hook applies the formatter to staged Java files.
- Java 25 needs palantir-java-format 2.71.0 or later. Pin the version in the
  version catalog.

### Verification before implementation

ArchUnit and JaCoCo read class files, so each needs a release that supports
Java 25 class files. Confirm this when they are added to the version catalog.

### Consequences

- Good, because lock, grant and concurrency rules are tested against the real
  database engine, the same way in CI and locally.
- Good, because the core's architecture and formatting are checked by the
  build, not by review alone.
- Bad, because the database task needs Docker, or a disposable database, and
  takes longer than unit tests.
- Bad, because a coverage threshold can lead to tests that only raise the
  number. Tests named after rules, and the acceptance mapping of the
  [working plan](../design/star-schema-working-plan.md#completion-checklist),
  stay the main measure.

## More Information

- [ADR 0006: Layered convention plugins](0006-layered-convention-plugins.md)
- [ADR 0007: Per-service database schemas](0007-per-service-database-schemas.md)
- [ADR 0013: Strategic domain-driven design with command handlers](0013-domain-driven-design-with-command-handlers.md)
- [palantir-java-format](https://github.com/palantir/palantir-java-format)
- [Spotless issue on JDK 25 support](https://github.com/diffplug/spotless/issues/2468)
