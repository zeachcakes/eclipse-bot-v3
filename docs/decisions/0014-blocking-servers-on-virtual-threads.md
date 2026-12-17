---
status: accepted
date: 2026-12-18
decision-makers: Kanishk Gupta
---

# Blocking Java servers on virtual threads

## Context and Problem Statement

The Java servers run business commands against PostgreSQL and call several
external systems. These forces shape their runtime:

- Every guild command and worker step runs in one JDBC transaction through
  jOOQ, with row and advisory locks held until commit (SR-CTX-01, SR-CTX-03).
- A command spans several repository calls, so a transaction per repository
  method breaks atomicity and releases locks early. Spring binds a JDBC
  transaction to one thread.
- Inbound traffic is gRPC from the Discord service and Kafka records, not
  browser HTTP. The client libraries are blocking: gRPC Java stubs, Spring
  Kafka listeners, an HTTP client for the Clash of Clans (CoC) API and the
  Google Sheets client.
- The owner plans to track more clans. An estimate from the specified polling
  cadences (member lists every 2 minutes, Clan Games reads every 15 minutes)
  gives about 32 CoC API calls per second for 500 clans, roughly 10 in flight.
  It assumes 50 members per clan and about 300 ms per call, and leaves out
  wars, Clan War Leagues and raids, which add a little. The limits are the CoC
  API rate limit and PostgreSQL connections, not threads.

Which runtime model should the Java servers use?

## Considered Options

- A blocking stack on Java 25 virtual threads.
- A reactive stack with Spring WebFlux and R2DBC. The inbound adapter wraps
  each whole command in `Mono.fromCallable(...)` on a bounded scheduler.
- A reactive stack with one transaction and one `Mono` per repository method.

## Decision Outcome

Chosen option: "A blocking stack on Java 25 virtual threads", for every Java
server.

- The reactive stack with whole commands on a scheduler gives the same
  capacity, because the Hikari pool limits database concurrency either way. It
  needs two data access paths and two transaction managers, although guild has
  no use for R2DBC. It also puts pipelines, whose operators can switch threads,
  around code that blocks anyway.
- One transaction per repository method breaks SR-CTX-01.

### Runtime

- Servers set `spring.threads.virtual.enabled=true`. Request handling, Kafka
  listeners and scheduled tasks run on virtual threads.
- The server convention plugin
  ([ADR 0006](0006-layered-convention-plugins.md)) provides Spring MVC,
  Actuator, JDBC-backed jOOQ, Hikari and the PostgreSQL JDBC driver, without
  WebFlux or an R2DBC driver.
- Spring MVC serves Actuator only. Services do not expose business endpoints
  over HTTP.
- A server that serves gRPC adds the Spring gRPC server support itself. gRPC is
  the only inbound API between services
  ([ADR 0009](0009-discord-interaction-service.md)).
- Outbound HTTP calls use Spring `RestClient` over the JDK `HttpClient`, with
  explicit connect and read timeouts.

### Data access and transactions

- There is one data access path: JDBC through jOOQ. Each server has one Hikari
  pool, bound to Spring Boot's own `spring.datasource` settings, and Spring
  Boot's own JDBC transaction manager for that pool. jOOQ joins the Spring
  transaction.
- The runtime connects with the application role, through the settings that
  [ADR 0007](0007-per-service-database-schemas.md) names.
- Application code reaches the transaction through a transaction runner port
  ([ADR 0013](0013-domain-driven-design-with-command-handlers.md)). Its adapter
  uses `TransactionTemplate`.
- A JDBC transaction never spans a call to the CoC API, Kafka, Discord or
  Google Sheets.

### Concurrency limits

Virtual threads are cheap, so every shared resource gets an explicit limit:

- The Hikari pool size limits concurrent database work. Callers wait for a
  connection up to the pool's connection timeout.
- The CoC API client limits its rate and concurrency
  ([ADR 0017](0017-resilience4j-for-clash-of-clans-api-calls.md)).
- Collectors that fan out over many clans use bounded concurrency, not one
  unbounded task per clan.
- Code keeps no heavy per-thread caches in `ThreadLocal`.

Code may use `synchronized`. On Java 25 it does not pin a virtual thread to its
carrier thread (JEP 491).

### Scheduled work

- Spring `@Scheduled` methods trigger polling, due reminders and the outbox,
  delivery and kick workers.
- Each tick claims due rows in a short transaction, with the lease and fence
  columns of the schema or `FOR UPDATE SKIP LOCKED`. It does the external I/O
  outside the transaction and records the result in a new transaction
  (SR-NTF-03, SR-NTF-06 to SR-NTF-08).
- The claims let several instances run the same schedule, so no job-level lock
  such as ShedLock is used. Several collector instances also need a shared rate
  limit or separate API keys (ADR 0017).

### Configuration

- Settings bind to `@ConfigurationProperties` records with Jakarta Bean
  Validation. Startup fails fast on a missing or invalid setting. The error
  names the setting, never its value.
- Code does not read settings through `@Value`.

### To check when gRPC is added

These points are open until the first server adds gRPC:

- Spring gRPC 1.1 moved its auto-configuration to Spring Boot 4.1. A
  third-party report shows Spring gRPC 1.1.2 working with Spring Boot 4.2.0.
  Confirm the supported pairing from the Spring gRPC release notes.
- With Spring MVC on the classpath, Spring gRPC may host gRPC inside the
  servlet container instead of its own server. Choose and configure the
  separate gRPC server and port explicitly, so that MVC serves Actuator only.
- Confirm that gRPC service methods run on virtual threads when
  `spring.threads.virtual.enabled` is set. Configure the gRPC executor if they
  do not.

### Consequences

- Good, because a command is ordinary blocking Java: one transaction per call,
  readable stack traces, logging (MDC) and trace context that follow the
  thread, and plain JUnit tests.
- Good, because each server has one connection pool, one transaction manager
  and one database URL.
- Good, because the blocking client libraries need no reactive wrappers.
- Bad, because concurrency has no implicit cap: every shared resource needs an
  explicit limit, and a missing one shows up only under load.
- Neutral, because high-volume streaming, where a reactive stack does better,
  is not a requirement of any feature specification.

## More Information

- [Guild service rules](../design/guild-service-rules.md), for the SR-CTX and
  SR-NTF rules
- [Java services guide](../java-services.md)
- [JEP 444: Virtual Threads](https://openjdk.org/jeps/444)
- [JEP 491: Synchronize Virtual Threads without Pinning](https://openjdk.org/jeps/491)
- [Spring gRPC releases](https://github.com/spring-projects/spring-grpc/releases)
