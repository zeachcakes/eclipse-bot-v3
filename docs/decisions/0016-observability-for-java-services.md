---
status: accepted
date: 2026-12-18
decision-makers: Kanishk Gupta
---

# Observability for Java services

## Context and Problem Statement

Work in this system crosses several processes: Java business work, the
PostgreSQL outbox, Kafka, the Java delivery worker, gRPC and the Discord
service. A Discord outcome can be confirmed, failed or uncertain, and an
accepted Kafka message or gRPC request is not proof of a Discord action
(invariant 10 of the [feature specifications](../feature-specs/README.md)).
Operators need to follow one operation through these steps and see where it
stopped. Credentials and player verification tokens must never appear in logs
or messages (invariant 8).

What should every Java service provide?

## Considered Options

- Structured logs, metrics and distributed tracing.
- Structured logs and metrics, correlated by operation ID only.
- Structured logs only, until deployment is decided.

## Decision Outcome

Chosen option: "Structured logs, metrics and distributed tracing", because the
cross-process delivery path is the hardest part of the system to debug, and
trace context costs little once it is propagated from the start.

### Logs

- Services write structured JSON logs with Spring Boot's built-in structured
  logging.
- The mapped diagnostic context (MDC) carries the trace and span IDs and, where
  one exists, the operation identity of SR-CTX-04, such as a notification
  logical key or a command operation UUID.
- Logs never contain credentials, tokens, player verification tokens or
  resolved connection settings.

### Metrics

- Micrometer through Spring Boot Actuator exposes JVM, Hikari, gRPC, Kafka and
  HTTP client metrics.
- Services add domain metrics where they show health: delivery outcomes by
  confirmed, failed and uncertain; outbox backlog and age; expired leases; CoC
  API calls, throttling responses and open circuit breakers.

### Traces

- Micrometer Tracing with the OpenTelemetry bridge creates spans for gRPC calls,
  Kafka production and consumption, outbound HTTP and database transactions.
- Trace context propagates in W3C format through gRPC metadata and Kafka record
  headers. The relay should continue the trace that queued the work, which
  needs the trace context stored with each outbox entry. How it is stored is
  open: the notification schema has no column for it yet.
- The Discord service should propagate the same context when it adds tracing.

### Open

- The telemetry backend, the export endpoints and sampling are deployment
  decisions.
- Storage of the trace context in the outbox needs a schema change.

### Consequences

- Good, because one trace or operation ID follows a notification from its
  domain decision to the Discord outcome.
- Good, because outcome metrics make uncertain deliveries visible instead of
  hiding them in logs.
- Bad, because every adapter must propagate context, and continuing a trace
  through the outbox needs a schema change.
- Bad, because a telemetry backend must run somewhere before traces are useful.

## More Information

- [Notifications and delivery](../feature-specs/notifications-and-delivery.md)
- [Spring Boot structured logging](https://docs.spring.io/spring-boot/reference/features/logging.html#features.logging.structured)
- [Micrometer Tracing](https://docs.micrometer.io/tracing/reference/)
- [W3C Trace Context](https://www.w3.org/TR/trace-context/)
