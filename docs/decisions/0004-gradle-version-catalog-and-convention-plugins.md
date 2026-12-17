---
status: accepted
date: 2026-09-26
decision-makers: Kanishk Gupta
---

# Gradle version catalog and convention plugins for Java services

## Context and Problem Statement

[ADR 0002](0002-gradle-build-tool.md) makes the Java build a multi-project Gradle build. The bot has several services, and each Gradle module has its own `build.gradle`. If every build file declares its own dependency versions and its own Java, repository and test setup, the services drift apart. Where do dependency versions live, and how do services share build configuration?

## Decision Outcome

* `gradle/libs.versions.toml` is the only [version catalog](https://docs.gradle.org/current/userguide/version_catalogs.html). It serves the root build and the plugin build in `tools/gradle`. Every dependency and plugin version for these builds lives there.
* Build scripts refer to catalog entries by alias, as `libs.<alias>`, and never write a version inline. The scripts of the convention plugins look up the same aliases by name ([ADR 0005](0005-convention-plugins-included-build.md)). A library whose version comes from a BOM, such as the Spring Boot BOM or the JUnit BOM, has an alias without a version.
* Services and libraries share build configuration through convention plugins. ADR 0005 decides where the plugins live and how they are written. [ADR 0006](0006-layered-convention-plugins.md) decides what they contain and how related versions stay aligned.
* `settings.gradle` declares Maven Central as the dependency repository for every module. The build fails if a module declares its own repository.
* `gradle.properties` turns on the configuration cache. The convention plugins work with it, except for the database tasks ([ADR 0007](0007-per-service-database-schemas.md)).
* The catalog covers only code that Gradle builds. npm owns the Node.js dependencies ([ADR 0010](0010-centralized-development-workflow.md)).

### Consequences

* Good, because a version bump is a one-line change in `gradle/libs.versions.toml` that every service picks up.
* Good, because a new module needs only a `build.gradle` that applies one convention plugin and adds the module's own settings. No build logic is copied.
