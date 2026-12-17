# Java services guide

How to write the Java services. The decisions behind this guide are
ADRs [0013](decisions/0013-domain-driven-design-with-command-handlers.md) to
[0018](decisions/0018-protobuf-contracts-from-typespec.md); the build and the
database rules are in ADRs [0006](decisions/0006-layered-convention-plugins.md)
and [0007](decisions/0007-per-service-database-schemas.md). For the guild
service, the [rule catalog](design/guild-service-rules.md) defines the
behavior, and its SR-CTX section is binding for every command.

Until the convention plugin and catalog move to the blocking stack
([ADR 0014](decisions/0014-blocking-servers-on-virtual-threads.md)), the
existing catalog code still follows the reactive pattern. New code follows this
guide.

## Architecture and package layout

> **To be written by the project owner.** This section defines the bounded
> contexts of each service, the package layout, where handlers, aggregates,
> policies, ports and adapters live, and which calls between contexts are
> allowed. The ArchUnit rules implement it. Until it is filled in, do not
> create packages or cross-cutting types without asking.

## Command handlers

One handler per command or worker step of the rule catalog. A handler
typically runs these steps, in this order. When a rule in the catalog orders
its steps differently, such as checking a permission only after a lock, the
rule wins.

1. Validate the input and build the typed command. Invalid input is an
    [input] failure.
2. Open the transaction through the transaction runner port. Everything below
    runs inside it.
3. Take the locks in the order of SR-CTX-03, through the lock methods of the
    repository ports. Discover immutable identifiers first when the order needs
    them, then lock and revalidate.
4. Check idempotency (SR-CTX-04): read the stored call for the operation
    identity, return its stored result when the arguments match, fail with
    [conflict] when they differ. This comes before the permission check, so a
    retry after the actor lost a role returns the stored result (SR-ACT-01,
    SR-MOD-03, DEC-10).
5. Check permission (SR-AUTH) from the actor that the Discord service relayed.
    Never take an actor from a payload field.
6. Take "now" from the injected `Clock`, after the locks when the result
    depends on order (SR-CTX-02).
7. Apply the rule: call policies, value objects and, for workflow records, the
    aggregate's transition methods.
8. Write the source rows, then the derived rows and history facts, then any
    outbox entry, all before the commit.
9. Return a result record. Expected failures are thrown as the sealed failure
    types and roll the transaction back.

Never call the CoC API, Kafka, Discord, gRPC or Google Sheets inside the
transaction. A step that needs external I/O ends its transaction, does the
I/O, and records the outcome in a new transaction.

An illustrative shape, with names that are not a layout decision:

```java
public LinkResult handle(LinkAccount command) {
    return transactions.inTransaction(() -> {
        PlayerAccount player = accounts.lockPlayer(command.playerTag()); // SR-ACC-09 step 1
        // ... primary locks in ascending user key, rule checks, writes ...
        return LinkResult.linked(linkKey);
    });
}
```

## Aggregates, policies and reads

- **Aggregates** only for single-row state machines: the transfer request
  (SR-ACC-08), the kick decision (SR-MOD-07) and the notification operation
  (SR-NTF-01, SR-NTF-03). An aggregate checks a transition and changes its own
  state. It does not load or lock other records; the handler does that.
- **Policies and value objects** hold calculations, such as Clan Games
  proration, XP sampling, rank thresholds, GMT warning months and reporting
  periods. They are pure: no I/O, no clock reads, no mutable state.
- **Reads** go through read ports that query the views. They never load
  aggregates.
- **No in-process event bus.** Derived writes are explicit in the handler.
  Effects in another context or outside the service go through the outbox.

## Ports and adapters

- The core depends on the JDK, JSpecify and the shared kernel only. No Spring,
  jOOQ, Reactor, gRPC or Kafka types in domain or application code. ArchUnit
  enforces this in the ordinary `test` task.
- **Transaction runner:** runs one unit of work in one JDBC transaction and
  rolls back on any exception. Its adapter uses `TransactionTemplate`.
- **Locks:** lock methods on the repository ports, named after what they lock.
  Adapters implement them with `SELECT … FOR UPDATE` or
  `pg_advisory_xact_lock`.
- **Repositories:** map jOOQ records to domain types by hand. Insert facts;
  update only the columns that SR-GRANT allows. jOOQ types stay in the
  adapter.
- **Clock:** inject `java.time.Clock`. Compute GMT months, seasons and
  reporting periods in UTC or the configured zone, never the JVM default.

## Failures

Expected failures are a sealed exception hierarchy, one subtype per failure
class of SR-CTX-05. Inbound gRPC adapters map each class to one status. The
statuses below are a proposed default; settle them with the gRPC contract work
([issue 46](https://github.com/zeachcakes/eclipse-bot-v3/issues/46)).

| Class | Meaning | gRPC status |
| --- | --- | --- |
| [permission] | The actor lacks the capability | `PERMISSION_DENIED` |
| [rule] | A business rule rejects the request | `FAILED_PRECONDITION` |
| [input] | An argument is invalid, missing or in the future | `INVALID_ARGUMENT` |
| [missing] | A referenced row does not exist | `NOT_FOUND` |
| [conflict] | A retry differs from the stored call, or a unique or exclusion constraint rejected the write | `ABORTED` |

- The persistence adapter translates `23505` and `23P01` into [conflict], with
  a message derived from the constraint name.
- Bugs and infrastructure faults stay ordinary unchecked exceptions and map to
  `INTERNAL` or `UNAVAILABLE`.
- A failure message is safe to show the user. It never contains a credential,
  a token or a resolved setting.

## Types and code style

- One record per identifier, validated in its compact constructor: Discord
  user, role and channel IDs as `long`, player and clan tags as validated
  strings, and surrogate keys of the schema.
- Records for value objects, commands and results. No Lombok.
- NullAway treats the base package as non-null. Use `@Nullable` only where
  null has a meaning.
- Spotless with palantir-java-format formats the code; `check` fails on
  unformatted code.
- Cite rule and requirement IDs in Javadoc where a method implements a rule.

## Configuration

- Bind settings to `@ConfigurationProperties` records with Jakarta Bean
  Validation, so startup fails fast. Error messages name the setting, never its
  value.
- Do not use `@Value`.
- Local settings come from the root `.env` through mise
  ([ADR 0010](decisions/0010-centralized-development-workflow.md)).

## Runtime, scheduling and outbound calls

- Servers run on virtual threads with a blocking stack. Spring MVC serves
  Actuator only; inter-service calls use gRPC.
- Give every shared resource an explicit limit: the Hikari pool for the
  database, the Resilience4j rate limiter and bulkhead for the CoC API, and
  bounded concurrency for fan-out over clans.
- `@Scheduled` methods trigger work. Each tick claims due rows with leases and
  fences or `FOR UPDATE SKIP LOCKED`, does external I/O outside the
  transaction, and records the result in a new transaction.
- The CoC API client uses `RestClient` over the JDK `HttpClient` with explicit
  timeouts, wrapped by Resilience4j decorators applied in code
  ([ADR 0017](decisions/0017-resilience4j-for-clash-of-clans-api-calls.md)). A
  failed read is missing coverage, never zero activity.

## Contracts

- gRPC services and Kafka messages are written in TypeSpec and emitted as
  proto3 ([ADR 0018](decisions/0018-protobuf-contracts-from-typespec.md)). Do
  not edit emitted `.proto` files.
- Kafka record values are binary protobuf. Record keys and partitioning are
  decided with the envelope in
  [issue 46](https://github.com/zeachcakes/eclipse-bot-v3/issues/46).
- CI runs `buf lint` and `buf breaking`. A breaking change needs a new
  versioned package.

## Testing

| Layer | Task | What it covers |
| --- | --- | --- |
| Unit | `test` | Policies, value objects, aggregates, handlers with fake ports |
| Architecture | `test` | ArchUnit rules for layers, contexts and the pure core |
| Database | Separate task and CI step | Repositories, locks, grants, constraint translation, idempotency, concurrent workers |

- Unit tests use no database and no full Spring context. Use fixed or stepping
  clocks.
- Database tests use Testcontainers PostgreSQL 18, migrate as the migration
  role and run as the application role. Locally, they may use a disposable
  database on an existing server, never the development database.
- Concurrency acceptance cases use two connections on separate threads.
- Name tests after the rule and requirement they prove, for example
  `SR-ACC-09 transfer completes without a primary (LINK-002)`.
- JaCoCo enforces a threshold on domain and application code only.

## Observability

- Structured JSON logs. Put the trace and span IDs and the operation identity
  in the MDC.
- Micrometer metrics through Actuator, including delivery outcomes (confirmed,
  failed, uncertain), outbox backlog and CoC API throttling.
- OpenTelemetry traces propagated through gRPC metadata and Kafka headers.
  Continuing a trace through the outbox needs a schema change (open).
- Never log credentials, tokens, player verification tokens or resolved
  connection settings.

## Checklist for a new handler

- [ ] The handler cites its SR rule and requirement IDs.
- [ ] Locks follow SR-CTX-03; "now" is taken after them where order matters.
- [ ] Idempotency follows SR-CTX-04, with a stable operation identity.
- [ ] Source rows, derived rows and outbox entries commit together.
- [ ] No external I/O inside the transaction.
- [ ] Each failure uses its SR-CTX-05 class; constraint violations are
      translated.
- [ ] Unit tests cover the rule; database tests cover locks, grants and races.
- [ ] Logs and metrics carry the operation identity and no secrets.

## Open items

- Authentication between the Discord service and the Java services.
- Graceful shutdown and readiness: draining gRPC calls, Kafka consumers and
  leased work.
- Transaction isolation level and retry on deadlock or serialization failure.
- The JaCoCo threshold value.
- Rate-limit, timeout and retry values for the CoC API.
- The telemetry backend, export and sampling.
- A schema column for the outbox's trace context.
- The gRPC status for each failure class, and the Kafka record keys
  ([issue 46](https://github.com/zeachcakes/eclipse-bot-v3/issues/46)).
