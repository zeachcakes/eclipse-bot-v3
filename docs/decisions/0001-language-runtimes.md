---
status: accepted
date: 2026-09-23
decision-makers: Kanishk Gupta
---

# Language runtimes: Java, Python and Node.js for the bot, Ruby for dev tooling

## Context and Problem Statement

The repository pins its development tools with mise. The linters, formatters and pre-commit hooks need language runtimes, and the bot itself needs a base stack. Which runtimes do we pin, and what is each one for?

## Decision Outcome

Pin four runtimes in `mise.toml`:

| Runtime | Version          | Role                                                              |
|---------|------------------|-------------------------------------------------------------------|
| Java    | Temurin 25 (LTS) | Backend services                                                  |
| Node.js | 24 (LTS)         | Discord service ([ADR 0009](0009-discord-interaction-service.md)) |
| Python  | 3.14             | Bot runtime, role not decided; repository tooling also uses it    |
| Ruby    | 4.0              | Dev tooling only, not in the bot                                  |

Java and Node.js follow their LTS lines. Exact versions and checksums live in `mise.toml` and `mise.lock`.

Ruby exists for tools and pre-commit hooks that need it. Bot code must not depend on Ruby.

### Consequences

* Good, because every contributor and CI job gets the same runtime versions from `mise install`.
* Good, because Python is also available to Python-based tools such as `pipx` and `pre-commit`.
* Bad, because three bot runtimes mean three toolchains to build, test and keep current.
* Open: which part of the bot uses Python, how its dependencies are pinned, and whether Gradle builds it.
* Record in this ADR any runtime that is added or removed, or that changes role.
