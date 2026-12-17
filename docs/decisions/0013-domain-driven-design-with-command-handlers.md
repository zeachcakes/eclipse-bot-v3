---
status: accepted
date: 2026-12-18
decision-makers: Kanishk Gupta
---

# Strategic domain-driven design with command handlers

The day-to-day practices that follow from this decision are in the
[Java services guide](../java-services.md).

## Context and Problem Statement

[ADR 0012](0012-guild-star-schema.md) puts the business rules, workflows and
permission checks of the guild service in Java. The
[guild service rules](../design/guild-service-rules.md) describe them as
ordered steps. A typical rule, SR-ACC-09 (link an account), does all of this
in one transaction (SR-CTX-01):

- it takes row locks and advisory locks across several tables, in the fixed
  order of SR-CTX-03, before it reads the state it decides on;
- it returns early when the link already exists, or only queues a read and
  changes nothing else when a Clan Games boundary read is missing;
- it checks idempotency by locking an operation identity and comparing the
  stored call (SR-CTX-04);
- it inserts append-only facts and history rows together with the source row.

The project owner wants Domain-Driven Design (DDD) and production-grade
structure for the Java services. Which parts of DDD fit rules of this shape,
and how is the structure kept honest as sixteen workstreams land?

## Considered Options

- Full tactical DDD: aggregates own every invariant, repositories load and save
  whole aggregates, and domain events drive derived writes.
- Strategic DDD with command handlers: bounded contexts and a shared kernel,
  one handler per rule that owns its transaction, locks and writes, and
  aggregates only for single-row state machines.
- Plain transaction scripts with no domain model or context boundaries.
- Separate Java services per bounded context.

## Decision Outcome

Chosen option: "Strategic DDD with command handlers". The rule catalog
already reads as handlers: SR-CTX-01 says "the method that writes the source
row also writes the derived rows, before the commit", and ADR 0012 names
"collectors, command handlers and delivery workers". Locks that come before
loads and cross several tables, early returns and command-level idempotency
would leak out of aggregate repositories. Most writes are append-only inserts
whose invariants the database already backs, so there is little mutable
aggregate state to protect. Plain transaction scripts would lose the context
boundaries, the value types and the testable policies. Separate services would
put the shared dimensions and account links across ownership boundaries, which
ADR 0012 rejected.

### Strategic design

- Each Java service is one deployable, a modular monolith. Its bounded
  contexts are explicit modules. For guild they follow the sections of the
  rule catalog, such as access and configuration, accounts, membership, wars,
  Clan Games, CWL, moderation, chat XP and notifications.
- A small shared kernel holds what every context needs, such as the identity
  types of the shared dimensions. Its exact contents are part of the layout
  that the project owner defines.
- The ubiquitous language is the language of the feature specifications and
  the rule catalog. Code, tests and commits cite requirement IDs (`LINK-002`)
  and rule IDs (`SR-ACC-09`).
- The project owner defines the package layout, the module list and the rules
  for calls between contexts in the [Java services guide](../java-services.md).

### Tactical design

- **Command handlers.** One handler per command or worker step of the rule
  catalog. The handler owns the transaction, takes the locks in SR-CTX-03
  order, checks idempotency (SR-CTX-04), applies the rule and writes the
  source rows, the derived rows and any outbox entry before the commit.
- **Aggregates** only for records that are a state machine on one row, where
  the transition rules are worth guarding in one place: the account transfer
  request (SR-ACC-08), the kick decision (SR-MOD-07) and the notification
  operation with its lease and fence (SR-NTF-01, SR-NTF-03). Add another only
  when a record has the same shape. An aggregate checks a transition and
  changes its own state; it does not load or lock other records.
- **Policies and value objects** for calculations: Clan Games proration and
  rounding, XP sampling, rank thresholds, GMT warning months and reporting
  periods. They are pure functions with no I/O.
- **Reads** query the views and read models directly, through read ports. They
  do not load aggregates.
- **No in-process event bus.** A handler writes its derived rows explicitly in
  the same transaction. Effects in another context or outside the service go
  through the transactional outbox to Kafka (NOTIFY-001, NOTIFY-003).

### Dependency rule

- The domain and application code is plain Java. It depends on the JDK,
  JSpecify and the shared kernel only: no Spring, jOOQ, Reactor, gRPC or Kafka
  types.
- The core reaches infrastructure through ports that adapters implement: a
  transaction runner that runs one unit of work in one JDBC transaction, lock
  methods on the repository ports, repositories and read ports, and the
  injected `java.time.Clock` (SR-CTX-02).
- Repositories map jOOQ records to domain types by hand. jOOQ types never leave
  the persistence adapter. A save inserts new facts and updates only the
  columns that SR-GRANT allows. No ORM is added.
- ArchUnit tests in each service's ordinary `test` task fail the build when a
  layer or context rule is broken.

### Failures

- Expected failures use a sealed exception hierarchy with one subtype per
  failure class of SR-CTX-05: permission, rule, input, missing and conflict. A
  thrown failure rolls back the transaction.
- The persistence adapter translates PostgreSQL `23505` (unique) and `23P01`
  (exclusion) into the conflict failure, with a message derived from the
  constraint name.
- Inbound adapters map each failure class to one gRPC status. Bugs and
  infrastructure faults stay ordinary unchecked exceptions.

### Types and code style

- One record per identifier, such as a Discord user ID or a player tag,
  validated in its compact constructor. Discord snowflakes are `long` in Java.
- Records for value objects, commands and results. No Lombok.
- NullAway treats the base package as non-null; mark `@Nullable` only where
  null has a meaning.

### Consequences

- Good, because the code follows the rule catalog step by step, so a reviewer
  can check a handler against its SR rule, including its lock order.
- Good, because the core is testable without Spring or a database, and ArchUnit
  keeps it that way.
- Good, because contexts can still be extracted later: they are explicit, and
  cross-context effects already go through the outbox.
- Bad, because handlers carry more of the logic than aggregates would, so
  shared steps (authorization, idempotency) need deliberate reuse to avoid
  duplication.
- Bad, because hand-mapped repositories are more code than an ORM, written for
  each table a handler writes.
- Neutral, because the first choice in the discussion was full tactical DDD;
  the owner switched after tracing SR-ACC-09 against it.

## More Information

- [ADR 0012: Guild star schema](0012-guild-star-schema.md)
- [ADR 0014: Blocking Java servers on virtual threads](0014-blocking-servers-on-virtual-threads.md)
- [Guild service rules](../design/guild-service-rules.md), especially SR-CTX
- [Java services guide](../java-services.md)
