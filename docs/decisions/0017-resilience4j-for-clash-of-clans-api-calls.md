---
status: accepted
date: 2026-12-18
decision-makers: Kanishk Gupta
---

# Resilience4j for Clash of Clans API calls

## Context and Problem Statement

The Java services own every call to the Clash of Clans (CoC) API
([ADR 0009](0009-discord-interaction-service.md)). Collectors poll member lists
every 2 minutes (MEM-002) and Clan Games counters every 15 minutes (CG-004),
plus wars, CWL groups and raids, for every tracked clan. The owner plans to
track more clans.

The API's rate limit is not documented in the
[API evidence](../feature-specs/api-evidence.md), and API keys are bound to
IP addresses. A burst of calls, a slow response or an outage must not exhaust
threads or connections, and a failed read must be recorded as missing
coverage, never as zero activity (invariant 6 of the
[feature specifications](../feature-specs/README.md)).

How should the client limit, retry and isolate its calls?

## Considered Options

- Resilience4j: rate limiter, retry, circuit breaker and bulkhead.
- Spring Framework 7's `@Retryable` and `@ConcurrencyLimit`, plus a small
  hand-written token bucket.
- A hand-written retry, backoff and token bucket.

## Decision Outcome

Chosen option: "Resilience4j", because it covers rate limiting, retries,
circuit breaking and concurrency limits in one framework-neutral library with
Micrometer metrics, and the alternatives need hand-written rate limiting.

- One CoC API client adapter. It uses `RestClient` over the JDK `HttpClient`
  with explicit connect and read timeouts
  ([ADR 0014](0014-blocking-servers-on-virtual-threads.md)).
- One shared rate limiter for all collectors that use the same API key.
- Retry with exponential backoff and jitter for throttling responses (HTTP 429),
  server errors and I/O failures. Honour `Retry-After` when the API sends it.
  Never retry other client errors.
- A circuit breaker opens on sustained failures, so collectors stop calling a
  failing API and record missing coverage.
- A bulkhead limits concurrent calls, because virtual threads put no implicit
  cap on them.
- Collectors spread their poll times with jitter instead of polling every clan
  at the same instant.
- Calls never run inside a JDBC transaction (ADR 0014). A collector reads, then
  writes what it observed in a new transaction.
- The adapter applies the Resilience4j decorators in code rather than through
  annotations, so the order of the decorators is explicit and testable without
  AOP proxies.
- Limits, timeouts and retry settings bind to validated configuration
  properties. Their values are open until the API's real limits are measured.
- Use the `resilience4j-spring-boot4` module, first released in 2.4.0, and
  Resilience4j's Micrometer integration for metrics. Pin the version in the
  version catalog and check that its BOM contains the Boot 4 module.

### Consequences

- Good, because one place controls how hard the service hits the API, however
  many clans and collectors run.
- Good, because throttling and open circuits are visible as metrics
  ([ADR 0016](0016-observability-for-java-services.md)).
- Bad, because rate-limit values are guesses until measured, and a wrong value
  either wastes capacity or causes throttling.
- Bad, because a rate limiter in one process does not coordinate several
  instances that share an API key. Running several collector instances needs a
  shared limit or separate keys.

## More Information

- [ADR 0014: Blocking Java servers on virtual threads](0014-blocking-servers-on-virtual-threads.md)
- [API evidence and limitations](../feature-specs/api-evidence.md)
- [Resilience4j releases](https://github.com/resilience4j/resilience4j/releases)
- [Resilience4j issue on Spring Boot 4 support](https://github.com/resilience4j/resilience4j/issues/2371)
