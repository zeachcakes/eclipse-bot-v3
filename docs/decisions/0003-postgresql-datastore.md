---
status: accepted
date: 2026-09-23
decision-makers: Kanishk Gupta
---

# PostgreSQL as the datastore, run locally with Docker Compose

## Context and Problem Statement

The bot needs a datastore for the clan and player data that it fetches from the Clash of Clans API. Which database do we use, and how does a developer run it locally without installing it on the host?

## Decision Outcome

Use PostgreSQL 19. For local development, run the official `postgres` image with Docker Compose:

* `compose.yaml` at the repository root defines one `postgres` service.
* The image is the Debian (`trixie`) variant. `compose.yaml` pins it by tag and by the digest of its multi-arch index, so every developer pulls the same bytes. Update the tag and the digest together.
* Credentials, database name and host port come from the root `.env` ([ADR 0010](0010-centralized-development-workflow.md)).
* The port binds to `127.0.0.1` only.
* Data lives in the named volume `postgres-data`, mounted at `/var/lib/postgresql`. The image keeps data in a version-specific directory under that path (`19/docker` for PostgreSQL 19), which lets a later major upgrade use `pg_upgrade --link`.
* Docker is a host prerequisite, like mise. It is not pinned in `mise.toml`, because it is not a language runtime or a CLI tool that mise manages.

### Consequences

* Good, because no developer installs PostgreSQL on the host, and everyone runs the same version.
* Good, because `docker compose down -v` gives a clean database in one command.
* Good, because the Debian (`trixie`) image uses glibc collations, the same as most production hosts and managed PostgreSQL services.
* Bad, because local work with the database needs a running Docker daemon.
* Bad, because PostgreSQL 19 is newer than the latest version that Flyway 13.15.0 has been verified with (18). Flyway logs this at each migration. CI migrates, builds and tests on 19.0 without a failure.
* Open: where production PostgreSQL runs.
