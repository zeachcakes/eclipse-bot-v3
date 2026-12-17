---
status: accepted
date: 2026-12-18
decision-makers: Kanishk Gupta
---

# Blocking Java servers on virtual threads

This decision supersedes the runtime access section of
[ADR 0007](0007-per-service-database-schemas.md) and changes the server
convention described in [ADR 0006](0006-layered-convention-plugins.md).
Schema ownership, preparation and roles in ADR 0007 are unchanged. The
convention plugin and the catalog service still use the reactive stack until
the implementation lands.

## Context and Problem Statement

ADR 0007 made the services reactive: Spring WebFlux and R2DBC, with blocking
jOOQ work wrapped in `Mono.fromCallable` on a bounded `jdbcScheduler`. The
catalog example puts that wrapper, and a transaction, inside each repository
method.

The guild service changes the picture:

- Every guild command and worker step runs in one JDBC transaction through
  jOOQ, with row and advisory locks held until commit (SR-CTX-01, SR-CTX-03).
  Guild has no use for R2DBC.
- A command spans several repository calls, so a transaction per repository
  method breaks atomicity and releases locks early. Spring binds a JDBC
  transaction to one thread, and Reactor operators can switch threads.
- Inbound traffic is gRPC from the Discord service and Kafka records, not
  browser HTTP. The other libraries in view, gRPC Java stubs, Spring Kafka
  listeners, an HTTP client for the Clash of Clans (CoC) API and the Google
  Sheets client, are blocking.
- The owner plans to track more clans. An estimate from the specified polling
  cadences (member lists every 2 minutes, Clan Games reads every 15 minutes)
  gives about 28 CoC API calls per second for 500 clans, roughly 10 in flight.
  It assumes 50 members per clan and about 300 ms per call, and leaves out
  wars, CWL and raids, which add a little.
  The limits are the CoC API rate limit and PostgreSQL connections, not
  threads.

Which runtime model should the Java servers use?

## Considered Options

- Keep WebFlux and R2DBC, and let the inbound adapter wrap each whole command
  in `Mono.fromCallable(...)` on `jdbcScheduler`.
- A blocking stack on Java 25 virtual threads, without WebFlux, R2DBC or
  Reactor.
- Keep the catalog pattern of one transaction and one `Mono` per repository
  method.

## Decision Outcome

Chosen option: "A blocking stack on Java 25 virtual threads", for every Java
server. The reactive option gives the same capacity, because the Hikari pool
limits database concurrency either way, but it keeps two data access paths,
two transaction managers and thread-hopping pipelines around code that blocks
anyway. The per-repository option breaks SR-CTX-01.

### Runtime

- Servers set `spring.threads.virtual.enabled=true`. Request handling, Kafka
  listeners and scheduled tasks run on virtual threads.
- `spring-boot-server-conventions` drops WebFlux, R2DBC, the R2DBC driver and
  Reactor test support. It keeps JDBC-backed jOOQ, Hikari and the PostgreSQL
  JDBC driver, and adds Spring MVC and Actuator. MVC serves Actuator only;
  services do not expose business endpoints over HTTP.
- A server that serves gRPC adds the Spring gRPC server support itself. gRPC is
  the only inbound API between services (ADR 0009).
- Outbound HTTP calls use Spring `RestClient` over the JDK `HttpClient`, with
  explicit connect and read timeouts.

### Data access and transactions

- One data access path: JDBC through jOOQ, with one Hikari pool and one JDBC
  transaction manager. With no R2DBC `ConnectionFactory`, Spring Boot's own
  `DataSource` and transaction manager configuration applies again, so the
  custom `app.jdbc` data source, the named `jdbcTransactionManager` and the
  `jdbcScheduler` go away.
- The runtime connects with the application role through `<SERVICE>_DB_URL`,
  `<SERVICE>_APP_DB_USER` and `<SERVICE>_APP_DB_PASSWORD`. The
  `<SERVICE>_R2DBC_URL` setting is removed.
- Application code reaches the transaction through a transaction runner port
  ([ADR 0013](0013-domain-driven-design-with-command-handlers.md)). Its adapter
  uses `TransactionTemplate`. A JDBC transaction never spans a call to the CoC
  API, Kafka, Discord or Google Sheets.

### Concurrency limits

Virtual threads are cheap, so every shared resource gets an explicit limit:

- The Hikari pool size limits concurrent database work. Callers wait for a
  connection up to the pool's connection timeout.
- The CoC API client limits its rate and concurrency
  ([ADR 0017](0017-resilience4j-for-clash-of-clans-api-calls.md)).
- Collectors that fan out over many clans use bounded concurrency, not one
  unbounded task per clan.
- No heavy per-thread caches in `ThreadLocal`.

Since JDK 24, `synchronized` no longer pins a virtual thread to its carrier,
so no rule against it is needed on Java 25.

### Scheduled work

- Spring `@Scheduled` methods trigger polling, due reminders and outbox,
  delivery and kick workers.
- Each tick claims due rows in a short transaction, with the lease and fence
  columns of the schema or `FOR UPDATE SKIP LOCKED`, does the external I/O
  outside the transaction, and records the result in a new transaction
  (SR-NTF-03, SR-NTF-06 to SR-NTF-08). Several instances can run the same
  schedule safely; no job-level lock such as ShedLock is used.

### Configuration

- Settings bind to `@ConfigurationProperties` records with Jakarta Bean
  Validation. Startup fails fast on a missing or invalid setting. The error
  names the setting, never its value.
- Code does not read settings through `@Value`.

### Catalog migration

The catalog example moves to the same model: `JdbcItemRepository` returns plain
values, `JdbcConfiguration` loses its scheduler and custom data source, and the
R2DBC settings leave `application.yml`, `.env.example` and the development
guide.

### Verification before implementation

Check these when the dependencies are added to the version catalog:

- Spring gRPC 1.1 moved its auto-configuration to Spring Boot 4.1. A
  third-party report shows Spring gRPC 1.1.2 working with Spring Boot 4.2.0.
  Confirm the supported pairing from the Spring gRPC release notes.
- With Spring MVC on the classpath, Spring gRPC may host gRPC inside the
  servlet container instead of its own server. Choose and configure the
  separate gRPC server and port explicitly, so that MVC serves Actuator only.
- Confirm that gRPC service methods run on virtual threads when
  `spring.threads.virtual.enabled` is set; configure the gRPC executor if not.

### Consequences

- Good, because a command is ordinary blocking Java: one transaction per call,
  readable stack traces, MDC and trace context that just work, and plain JUnit
  tests.
- Good, because one connection pool, one transaction manager and one database
  URL replace the two access paths of ADR 0007.
- Good, because the blocking client libraries need no reactive wrappers.
- Bad, because concurrency has no implicit cap: every shared resource needs an
  explicit limit, and a missing one shows up only under load.
- Bad, because the convention plugin, catalog, the development guide and ADR
  0006 and ADR 0007 need changes before guild server work starts.
- Neutral, because high-volume streaming, where reactive does better, is not
  a requirement of any feature specification.

## More Information

- [ADR 0006: Layered convention plugins](0006-layered-convention-plugins.md)
- [ADR 0007: Per-service database schemas](0007-per-service-database-schemas.md)
- [ADR 0009: Discord interaction service](0009-discord-interaction-service.md)
- [ADR 0013: Strategic domain-driven design with command handlers](0013-domain-driven-design-with-command-handlers.md)
- [JEP 444: Virtual Threads](https://openjdk.org/jeps/444)
- [JEP 491: Synchronize Virtual Threads without Pinning](https://openjdk.org/jeps/491)
- [Spring gRPC releases](https://github.com/spring-projects/spring-grpc/releases)
