---
status: accepted
date: 2026-10-21
decision-makers: Kanishk Gupta
---

# TypeScript and discord.js for Discord interactions

## Context and Problem Statement

The bot must accept commands in one Discord server and send scheduled
notifications there. It also needs persistence, Clash of Clans polling and
background jobs, which belong to the Java backend
([ADR 0001](0001-language-runtimes.md)). The project owner chose discord.js for
Discord interactions and gRPC for communication between the services.

Which service owns which work, how do they hand work to each other, and how is
the Discord service built?

## Considered Options

- A TypeScript discord.js service with its own npm package and root mise tasks.
- A Java service that also owns Discord interactions.
- A Node.js service that owns Discord interactions, persistence and jobs together.
- Driving the Node.js package through Gradle.

## Decision Outcome

Use a TypeScript discord.js service in `services/discord`. It is a separate npm
package, independent of the Java Gradle build.

### Service responsibilities

- Node.js owns the Discord gateway connection, interaction acknowledgements,
  command routing, Discord presentation and sending messages. It relays
  commands that need backend work to Java, which checks permissions
  ([ADR 0012](0012-guild-star-schema.md)).
- Java owns persistence, Clash of Clans API calls, polling, scheduled jobs and
  Kafka integration. The Discord service does not access PostgreSQL, consume
  Kafka or call the Clash of Clans API directly.
- Use gRPC between the services. Write the contracts in TypeSpec and emit proto3
  from them ([ADR 0018](0018-protobuf-contracts-from-typespec.md)).
- For scheduled notifications, Java keeps durable delivery work in PostgreSQL
  and publishes it through Kafka. A Java worker then calls the Discord service
  over gRPC, and the Discord service sends an ordinary Discord message. The
  [notification specification](../feature-specs/notifications-and-delivery.md)
  sets the retry and deduplication requirements.
- Scheduled notifications never use interaction tokens, because these expire
  after 15 minutes.

### Initial Discord behavior

- Start with `/ping` and `/help` in one configured guild. These commands call no
  backend, so the service runs without Java services, PostgreSQL, Kafka or a
  Clash of Clans API key.
- One shared command registry provides both the command definitions and the
  handlers.
- Use only `GatewayIntentBits.Guilds`. These commands need no privileged gateway
  intents and no access to message content.
- Read `DISCORD_TOKEN`, `DISCORD_APPLICATION_ID` and `DISCORD_GUILD_ID` from the
  process environment. The service has no dotenv file or loader of its own. Mise
  supplies the local settings
  ([ADR 0010](0010-centralized-development-workflow.md)).
- Keep Discord IDs as strings in this service, to preserve their 64-bit values.
- Register commands to the configured guild with the `discord:register` task.
  Registration replaces all of this application's commands in that guild. Run it
  only when command definitions change, never automatically at startup.
- Install the application in the guild with the `bot` and
  `applications.commands` scopes.
- Reply or defer within Discord's three-second initial-response window. A
  command that calls a backend must defer before it waits for that work. Node.js
  then renders and sends the result.

### Build and installation

- npm owns the dependencies, type checking, compilation and tests, with the
  package's own `package.json` and `package-lock.json`. Root mise tasks wrap the
  npm scripts ([ADR 0010](0010-centralized-development-workflow.md)).
- The pinned Node.js 24 runs TypeScript directly for development and command
  registration. Production runs JavaScript compiled to `dist`.
- Install dependencies with `npm ci --ignore-scripts`. It installs the committed
  dependency tree and runs no install lifecycle scripts.
- Checks need no Discord credentials and do not connect to Discord. The Gradle
  build does not check this service, so it has its own CI job.

The [service README](../../services/discord/README.md) covers setup and usage.

### Consequences

- Good, because Discord interactions can be built and tried without the Java
  backend.
- Good, because Discord-specific code stays in one service, while Java owns
  business operations and durable work.
- Good, because command registration and command execution use the same registry.
- Good, because the first commands need only Node.js and a Discord application
  installed in one guild.
- Good, because mise provides commands from the repository root while npm keeps
  the package's dependency and build configuration local to the service.
- Bad, because npm adds another dependency and build workflow to maintain.
- Bad, because scheduled notifications need a durable handoff with retries and
  deduplication across service failures.
- Open: the delivery contracts and the shared contract setup, which
  [issue 46](https://github.com/zeachcakes/eclipse-bot-v3/issues/46) decides.
  Each feature then adds the gRPC calls that its commands need.
- Open: authentication between the Discord service and the Java services, which
  the [Java services guide](../java-services.md#open-items) lists.

## More Information

- [Discord interactions](https://docs.discord.com/developers/interactions/receiving-and-responding)
  document the initial-response deadline and interaction-token lifetime.
- [Discord application commands](https://docs.discord.com/developers/docs/interactions/slash-commands)
  document guild registration and installation scopes.
- [Discord snowflakes](https://docs.discord.com/developers/reference#snowflakes)
  explain why IDs are serialized as strings.
