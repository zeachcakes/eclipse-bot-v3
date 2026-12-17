---
status: accepted
date: 2026-10-21
decision-makers: Kanishk Gupta
---

# Centralized development commands and local configuration

## Context and Problem Statement

The repository combines Java services, a TypeScript Discord service and local
PostgreSQL. Their build tools have different working directories, and separate
dotenv files would duplicate local configuration. Developers need one setup
entry point and one local environment file, without duplicating dependency
versions.

## Considered Options

- Root mise tasks around the npm, Gradle and Compose commands, with one root
  `.env` loaded by mise.
- Separate setup commands and dotenv files for each service.
- Declare application libraries as mise npm tools instead of npm dependencies.
- Enable the experimental mise dependency provider or install dependencies from
  runtime installation hooks.

## Decision Outcome

Chosen option: "Root mise tasks". The root `mise.toml` is the entry point for
development setup and commands. Mise runs the native build tools, and npm and
Gradle keep their own dependency and build configuration.

- Separate dotenv files would duplicate local configuration.
- The mise npm backend is for CLI tools. It does not replace the application
  manifest or the npm lockfile.
- The setup needs no experimental dependency provider or installation hook.

The [development guide](../development.md) has the setup steps and the
[command reference](../development.md#command-reference).

### Sources of configuration

| File | Owns |
| --- | --- |
| `mise.toml` | Runtime and tool versions, development tasks and local dotenv loading |
| `mise.lock` | Resolved tool versions and download verification data |
| `services/discord/package.json` | Project library requirements and npm scripts |
| `services/discord/package-lock.json` | Resolved npm dependency tree |
| `gradle/libs.versions.toml` | Java dependency and Gradle plugin versions ([ADR 0004](0004-gradle-version-catalog-and-convention-plugins.md)) |
| `.env` | Untracked local PostgreSQL, Discord, catalog and guild settings |
| `.env.example` | Shared setting names and blank placeholders |

Node.js is pinned only in `mise.toml`, and npm comes with that runtime. The
Discord package does not repeat the pin in `engines`. Its application libraries
and TypeScript are npm dependencies of the package itself.

Package changes stay in the service that owns them. Manifest and lockfile
changes are reviewed and committed together. The guide describes
[dependency updates](../development.md#dependency-updates).

### Setup and tasks

`mise.toml` sets `task.run_auto_install = true`, so mise installs missing
configured tools before it runs a task. `mise run setup` has no command of its
own and depends on `discord:install`. Mise therefore installs the pinned tools
and then runs `npm ci --ignore-scripts` once for the Discord package. Plain
`mise install` installs tools but not project libraries.

Setup does not create credentials, register Discord commands, start services or
prepare a database. Git hook installation is optional.

Task directories are anchored to `config_root`, so a task behaves the same from
a service directory as from the repository root. npm scripts are the source of
truth for package commands. The Discord check, test, build and runtime tasks do
not install dependencies, so rerun `discord:install` after a dependency change.
Only `setup` and `discord:ci` depend on installation.

Ordinary Java builds, including `java:build`, never prepare a database.
`catalog:prepare` and `guild:prepare` prepare a schema explicitly
([ADR 0007](0007-per-service-database-schemas.md)). `catalog:dev` prepares the
catalog schema before it starts the service
([ADR 0011](0011-schema-preparation-before-development-startup.md)).

### One local environment file

There is one untracked root `.env` and one root `.env.example`. Services have no
dotenv files of their own. The [setup steps](../development.md#getting-started)
create `.env` without overwriting an existing one, and
[local configuration](../development.md#local-configuration) describes its use.

The root configuration loads it with:

```toml
[env]
_.file = { path = "{% if env.MISE_NO_ENV | default(value='0') != '1' %}.env{% endif %}", redact = true }
```

Locally the directive resolves to `.env`. Mise anchors that path to the root
config and skips a missing file. When `MISE_NO_ENV=1`, the path is empty and
mise loads no file. The guard is deliberate: at the `min_version` in
`mise.toml`, mise honors its own `no_env` setting for `exec`, but not reliably
when it builds the environment of a task. Keep the guard so that CI tasks also
skip the file.

- Applications read their process environment. Gradle and the npm scripts do not
  load dotenv files. Compose reads the same root `.env`.
- Mise dotenv values replace existing process variables, even when the dotenv
  value is blank. ADR 0007 defines how a database task treats a blank variable,
  and [ADR 0006](0006-layered-convention-plugins.md) describes the tests for it.
- Every mise command and activated shell receives all shared values. This is not
  secret isolation between services. Do not print or commit those values.
- Commands validate only the settings they use. A developer who works only on
  the Discord service does not need to configure a database.

### CI and production

CI sets `MISE_NO_ENV=1`, so no dotenv file replaces the settings that a job
injects. Jobs call the shared tasks with `--skip-tools`, so that mise does not
install tools the job does not need.
[ADR 0008](0008-continuous-integration-and-repository-automation.md) describes
the jobs.

Production supplies configuration in the process environment and runs compiled
artifacts. It does not use `.env`.

### Consequences

- Good, because one setup command installs the toolchain and npm dependencies.
- Good, because root tasks behave the same in every working directory and in CI,
  while each build tool keeps its own dependency records.
- Good, because local configuration has one file.
- Bad, because all local mise subprocesses inherit the shared environment.
- Bad, because a blank variable in `.env` can override an exported value or a
  Gradle property.
- Bad, because the task wrappers must stay aligned with the package scripts and
  the underlying build commands.

## More Information

- [Task configuration](https://mise.jdx.dev/tasks/task-configuration.html)
  documents working directories and task dependencies.
- [Mise environments](https://mise.jdx.dev/environments/)
  documents root-relative dotenv loading and environment precedence.
- [The `no_env` setting](https://mise.jdx.dev/configuration/settings.html#no_env)
  disables loading of the config environment.
- [The npm backend](https://mise.jdx.dev/dev-tools/backends/npm.html)
  distinguishes CLI tool installation from application dependencies.
