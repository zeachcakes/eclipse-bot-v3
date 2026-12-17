---
status: accepted
date: 2026-09-23
decision-makers: Kanishk Gupta
---

# Gradle with the Groovy DSL as the build tool for Java

## Context and Problem Statement

The backend services run on Java ([ADR 0001](0001-language-runtimes.md)). The Java code needs a build tool to compile, test and package it. Which build tool do we use, and where does its version come from?

## Decision Outcome

Use Gradle through the Gradle Wrapper committed to the repository:

* `gradle/wrapper/gradle-wrapper.properties` pins the Gradle version, the `bin` distribution and its SHA-256, so the wrapper refuses a tampered download.
* Groovy DSL: `settings.gradle` and `build.gradle`.
* A multi-project build. The root project applies no plugins. It only sets the group and version, from `projectGroup` and `projectVersion` in `gradle.properties`. Each Java module is a subproject, which the build discovers automatically ([ADR 0005](0005-convention-plugins-included-build.md)).
* Gradle is not pinned in `mise.toml`. The wrapper is the only source of the Gradle version, and it runs on the JDK that mise pins. Dependabot updates the wrapper ([ADR 0008](0008-continuous-integration-and-repository-automation.md)). To upgrade it by hand, run `./gradlew wrapper --gradle-version <version> --gradle-distribution-sha256-sum <sha256>`.
* Gradle does not build the Discord service, which is a separate npm package ([ADR 0009](0009-discord-interaction-service.md)).

### Consequences

* Good, because contributors and CI need no global Gradle install. `./gradlew` downloads and verifies the pinned version.
* Good, because `./gradlew build` at the root builds and tests every subproject.
* Bad, because the Groovy DSL gives weaker IDE completion and type checks than the Kotlin DSL.
