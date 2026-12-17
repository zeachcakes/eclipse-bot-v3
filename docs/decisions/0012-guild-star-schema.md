---
status: accepted
date: 2026-11-13
decision-makers: Kanishk Gupta
---

# Guild star schema with business rules in Java

## Context and Problem Statement

The bot has to record Clash of Clans activity and run Discord utilities for one
server: clan membership, wars, Clan Games, raids, Clan War Leagues (CWL),
account links, chat XP, warnings, notifications and leaderboards. The
[feature specifications](../feature-specs/README.md) hold the requirements.

Much of that data is evidence, not state. The time of a read is not the time
when something happened in the game, a failed poll does not mean that a member
left, and a missing read does not mean zero. Several rules also cross features.
An account link says which Discord member owns a game account. The owner can
change during an event, and a role or an account link decides who may run a
command.

Each Java service owns its own schema
([ADR 0007](0007-per-service-database-schemas.md)), and only Java uses the
database ([ADR 0009](0009-discord-interaction-service.md)). Discord's API calls
a server a guild, so the Java service for this data is the guild service. How
should the data be modelled, and where should its rules and permission checks
live?

## Considered Options

- A star schema in one PostgreSQL schema that the guild service owns. The
  service implements the business rules and permission checks in Java, and
  PostgreSQL enforces declarative constraints.
- The same schema, with the business rules and permission checks in PL/pgSQL
  functions and triggers.
- The same schema, with every rule in Java and no constraints beyond primary
  keys.
- A normalised operational model now, with a separate analytical store later.
- Separate schemas for each feature (wars, Clan Games, moderation and so on).

## Decision Outcome

Use one star schema, owned by the guild service, with activity-specific facts
and shared dimensions. The guild service implements the business rules,
workflows and permission checks in Java. PostgreSQL enforces every invariant
that a declarative constraint can state. The schema contains no functions and no
triggers. The project owner selected the star schema and Java for its rules.

- The guild service is the only service that writes to its schema, so a rule in
  its domain layer covers all service code that writes: collectors, command
  handlers and delivery workers. Java gives that code refactoring, debugging,
  type checking and unit tests.
- Rules in PL/pgSQL would turn every rule change into a migration, so the
  versions of one function would be spread over many files. The tooling is
  weaker, and each command would need its own database function and grant.
- Having no constraints beyond primary keys was not chosen, because constraints
  cost little at runtime and hold for any writer, including an operator with a
  SQL prompt.
- A normalised model with a separate analytical store adds a second pipeline
  before any reporting need has been measured.
- Each service owns one schema, so separate schemas for each feature would put
  the shared dimensions and the account links across ownership boundaries.

The schema, the Java package, the settings and the tasks use the name `guild`.
Deployed migrations are immutable, so a schema change adds a version.

### What the database enforces

PostgreSQL enforces invariants with primary and foreign keys, `NOT NULL`,
unique and partial unique indexes, `CHECK` and exclusion constraints, and
generated columns. For example, an account has one current owner, its link
intervals cannot overlap, and a message that pings members has one send attempt.
Views serve read models and reports.

The running service uses the runtime role, which can insert facts but not delete
them. It can update only named columns that a later step fills in, never
identities or measures. Apart from those columns, recorded activity is
append-only, without a trigger. For the other tables, the grants list what the
service may change, by table and column
([SR-GRANT](../design/guild-service-rules.md#sr-grant-runtime-grants)).

### What the guild service implements

Everything else is Java in the guild service: commands, permission checks,
current-state projections, evidence rules, workers and calculations. The
[rule catalog](../design/guild-service-rules.md) defines each rule, with its
locks and its idempotency.
[ADR 0013](0013-domain-driven-design-with-command-handlers.md) describes how the
code is structured.

Each command and each worker step runs in one JDBC transaction
([ADR 0014](0014-blocking-servers-on-virtual-threads.md)). A rule that spans
rows takes a row lock or an advisory lock. Where a unique index covers the rule,
it also decides any race that remains. Set computations, such as the union of an
account's membership periods, can be SQL queries through jOOQ. The rule that
uses the result is Java.

### Model

The [design](../design/guild-star-schema.md) describes the dimensions, the facts
and the tables. These choices shape it:

- A database serves one Discord server, and a second community gets its own
  database. A guild key on every table was not chosen, because each environment
  serves one server and the extra columns would protect nothing.
- The project owner defined audit as activity history. The fact tables are that
  history, so the schema keeps no second copy of their rows. Only the
  configuration tables have a change history with the values before and after,
  because a change overwrites the old value. The guild service writes it in the
  same transaction as the change.
- Each poll of a member list, a war, a raid or a CWL group keeps one row as
  proof that it ran. What the poll observes is stored only when it changes.
  Storing the full member list at every poll, every 120 seconds, would add about
  52 million rows a year for four clans of 50 members.
- A report is one Discord message that is edited in place. Only the latest
  revision is sent. If the message was deleted in Discord, that revision creates
  a new one. Replacing the message, or posting a new one for each revision, was
  not chosen: the channel shows one current report, and an edit is safe to
  repeat. The cost is that an edit notifies nobody and that revision history is
  only in the database.

### Authorization

Permission checks run in the guild service against current evidence: confirmed
Discord roles, presence in the server, the developer allowlist (Discord users
with developer rights in the bot) and current account links. A historical role
never grants authority. Actor IDs come only from Discord interactions that the
Discord service relays (ADR 0009).

Only the owner developer can manage the developer allowlist
([CFG-004](../feature-specs/configuration-and-access.md#requirements)), and only
developers can read the configuration change history (CFG-005). The operator
seeds the first developer, who becomes the owner. Private account-link history,
Clan Games results and moderation history each have their own check.

The runtime role belongs to the guild service, not to a Discord member. Its
privileges limit what a defect in the service can change. They do not replace
the permission checks.

### Tests

Rules that need no database have unit tests in the ordinary build. Constraint,
concurrency and repository tests run against a disposable PostgreSQL database,
as their own task and CI step
([ADR 0015](0015-java-testing-and-code-quality.md)).

### Consequences

- Good, because the business rules live in one language, and a rule change ships
  with the service.
- Good, because the generated jOOQ model has tables and views only, and no
  signatures of SQL functions that the Java code must match.
- Bad, because rules that span rows depend on correct transactions and locks in
  Java. Examples are the rolling XP limit, the warning count that leads to a
  kick, and one report revision in flight at a time. Mistakes show only under
  concurrency, so these rules need tests against a real database.
- Bad, because SQL that an operator runs by hand skips every rule that only the
  service enforces.
- Bad, because the configuration change history depends on every configuration
  write going through the repository that records it.
- Bad, because a command takes several statements instead of one function call.
  That is acceptable for one Discord server.
- Bad, because the schema exists before the code that uses it. Tables for CWL
  planning and notification delivery may change when their workers are written.

## More Information

- [ER diagrams](../design/guild-er-diagram.md), generated from the migrated
  schema.
- [Guild schema guide](../../services/guild/schema/README.md): migrations and
  setup commands.
- [Working plan](../design/star-schema-working-plan.md): open gaps and
  decisions.
