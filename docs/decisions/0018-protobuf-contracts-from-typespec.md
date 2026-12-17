---
status: accepted
date: 2026-12-18
decision-makers: Kanishk Gupta
---

# Protobuf contracts from TypeSpec for gRPC and Kafka

## Context and Problem Statement

Java and the Discord service talk over gRPC
([ADR 0009](0009-discord-interaction-service.md)), and notification work flows
from the Java outbox through Kafka (NOTIFY-001). Both need typed contracts
shared by Java and TypeScript. The owner chose to author the gRPC contracts in
TypeSpec and emit proto3 from them. The delivery contracts and their toolchain
are tracked in [issue 46](https://github.com/zeachcakes/eclipse-bot-v3/issues/46).

What format should Kafka record values use, and how are breaking contract
changes caught?

## Considered Options

- Protobuf messages emitted from the same TypeSpec source as the gRPC
  contracts, checked with `buf`.
- JSON values described by JSON Schema.
- Protobuf with a schema registry, such as Confluent or Apicurio.

## Decision Outcome

Chosen option: "Protobuf messages emitted from the same TypeSpec source",
because one toolchain then covers both transports, and compatibility checks run
in CI without a registry service to operate.

- TypeSpec files are the source of every gRPC service and Kafka message. The
  `.proto` files are emitted from them, never edited by hand.
- A Kafka record value is a binary protobuf message. The record key, and so
  the partitioning and ordering of each operation kind, is decided with the
  envelope in issue 46.
- Each message carries its event version. A notification operation's
  `event_version` (SR-NTF-01) names the message version it was published with.
- CI runs `buf lint` and `buf breaking` against `main` on the emitted `.proto`
  files. A breaking change fails the pull request unless it moves to a new
  versioned protobuf package.
- [Issue 46](https://github.com/zeachcakes/eclipse-bot-v3/issues/46) decides
  the envelope, the location of the contracts, code generation, partition keys
  and the remaining details in its own ADR. That ADR also settles the pinned
  TypeSpec emitter versions and how CI obtains the `main` baseline for
  `buf breaking`: committed emitted files or emitting both revisions in CI.

### Consequences

- Good, because Java and TypeScript share one typed contract for both
  transports.
- Good, because breaking changes fail before merge instead of in production.
- Bad, because `@typespec/protobuf` is a preview emitter, so its versions must
  be pinned exactly and upgrades reviewed.
- Bad, because binary record values are not readable without the schema, which
  makes manual inspection of topics harder.

## More Information

- [Issue 46: Notifications: delivery contracts](https://github.com/zeachcakes/eclipse-bot-v3/issues/46)
- [ADR 0009: Discord interaction service](0009-discord-interaction-service.md)
- [Notifications and delivery](../feature-specs/notifications-and-delivery.md)
- [TypeSpec protobuf emitter](https://typespec.io/docs/emitters/protobuf/reference/)
- [buf breaking change detection](https://buf.build/docs/breaking/)
