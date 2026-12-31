---
status: accepted
date: 2026-10-20
decision-makers: Kanishk Gupta
---

# Layered convention plugins in the tools/gradle build

## Context and Problem Statement

Every Java module in the bot needs the same compiler checks and test setup. Services also share their Spring Boot setup, and schema modules share their Flyway and jOOQ setup. [ADR 0005](0005-convention-plugins-included-build.md) puts the convention plugins in an included build. Another repository already has working plugins in such a build, but they are tied to that repository. How do we reuse that layout without the coupling, what does each plugin contain, and how do related versions stay aligned?

## Considered Options

* Copy the other repository's convention plugins unchanged.
* Adapt its layout: a local included build with three layered convention plugins.
* Publish shared convention plugins to a repository and apply them by version.

## Decision Outcome

Chosen option: "Adapt its layout", because the layout already works, and everything that only makes sense in the other repository can be left out.

* Copying unchanged would bring the coupling along, such as an Amazon-only JDK, Maven publishing and Docker image tasks. The plugins that only fit the other repository are wired into the rest, so they cannot simply be deleted.
* Publishing needs an artifact repository and a release process, which this project does not have.

### Plugins

There are exactly three public plugins, and the other two build on the Java one:

```text
java-core-conventions
  + java-library
  + net.ltgt.errorprone

spring-boot-server-conventions
  + java-core-conventions
  + org.springframework.boot

service-schema-conventions
  + java-core-conventions
  + nu.studer.jooq
  + org.flywaydb.flyway
```

* `java-core-conventions` sets the Java toolchain, UTF-8 sources and the compiler flags `-Xlint:all -Xlint:-processing -Werror -parameters`. It applies Error Prone, with NullAway as an error for the `baseJavaPackage` namespace in `gradle.properties`, and rejects an invalid `baseJavaPackage`. It adds JSpecify, and its own JUnit BOM, Jupiter, AssertJ and JUnit Platform launcher, so a Java-only library builds and tests without Spring Boot, its BOM or a database. It uses `java-library`, because schema modules expose jOOQ types through `api`.
* Tests are plain Jupiter tests. JUnit 4 (`junit:junit`) is excluded everywhere. There is no Vintage engine, no custom test-name filter, and no globally enabled dynamic agent loading.
* `spring-boot-server-conventions` adds the Spring Boot plugin and BOM, Spring MVC, Actuator, JDBC-backed jOOQ, Hikari, the PostgreSQL JDBC driver and Spring Boot test support. [ADR 0014](0014-blocking-servers-on-virtual-threads.md) explains this runtime stack. `bootRun` first prepares the schema modules that the server declares as dependencies ([ADR 0011](0011-schema-preparation-before-development-startup.md)). Each server sets its own main class. Boot's default logging library is used. Boot's standard tasks, such as `bootBuildImage`, exist but are not part of any workflow.
* `service-schema-conventions` adds Flyway and jOOQ for one service schema, configured through the `schemaDatabase` extension. [ADR 0007](0007-per-service-database-schemas.md) describes it.

These rules apply to every convention:

* Conventions are applied only in real modules, never in the root project or in directory-only projects such as `services`.
* A convention never sets a group or main class, searches for sibling projects, changes another project, reads database settings during configuration, adds database work to `test`, or adds publishing or Docker tasks.
* Guava, jOOL, jqwik, Log4j2, Netty version overrides, pgvector and Spring Security are not added by default. Each needs its own decision.

[ADR 0015](0015-java-testing-and-code-quality.md) decides the formatting, coverage and architecture checks.

### Helper classes, classpath and tests

* Scripts only wire things together. Any other logic goes in Groovy classes in the `buildlogic` package next to them. Gradle creates extension and task types itself, so those must be classes.
* Third-party plugins used by the scripts (Error Prone, Spring Boot, Flyway, jOOQ) are `implementation` dependencies of `convention-plugins`. A catalog entry alone does not put a plugin on the scripts' classpath.
* A module that a tool loads as a plugin at run time goes on the same classpath as the tool. Flyway finds `flyway-database-postgresql` only through the class loader that loaded `flyway-core`, so that module is also an `implementation` dependency of `convention-plugins`.
* `convention-plugins` and the modules compile with the same Java 25 (LTS) toolchain, which is the JDK that mise pins ([ADR 0001](0001-language-runtimes.md)).
* `convention-plugins` has Jupiter tests. `DatabaseConnectionSettingsTest` covers how connection settings are resolved, including blank values and errors that never show a value. `StartupPreparationTest` runs builds with Gradle TestKit to check the startup preparation.

### Version alignment

* The jOOQ plugin's own `org.jooq` dependencies are excluded and `jooq-codegen` is pinned from the catalog, so the plugin's DSL, the generator and the runtime all use one jOOQ version. The jOOQ plugin defaults to a different jOOQ version, so `service-schema-conventions` sets `jooq.version` explicitly.
* Flyway never runs in a server. It runs in the schema tasks ([ADR 0007](0007-per-service-database-schemas.md)), where its version comes from the catalog, not from the version Spring Boot manages. Spring Boot's platform stays off the plugin build's classpath, so it cannot downgrade Flyway. The database tests apply the same migrations ([ADR 0015](0015-java-testing-and-code-quality.md)).
* The PostgreSQL JDBC driver is pinned in the catalog.
* Error Prone hooks into `javac` internals, so check it against the toolchain whenever the JDK changes. Error Prone and NullAway versions move together, because a NullAway release may not load with a different Error Prone release.
* Related pins change together. Check what actually resolves, not only what the catalog declares:

```sh
./gradlew -p tools/gradle :convention-plugins:dependencyInsight --configuration runtimeClasspath --dependency org.jooq
./gradlew -p tools/gradle :convention-plugins:dependencyInsight --configuration runtimeClasspath --dependency flyway-core
./gradlew :services:catalog:schema:dependencyInsight --configuration jooqGenerator --dependency org.jooq
./gradlew :services:catalog:server:dependencyInsight --configuration runtimeClasspath --dependency org.jooq
```

### Consequences

* Good, because logic beyond wiring lives in small typed classes that can be unit-tested.
* Bad, because the plugin build's own tests cover only the connection settings and the startup preparation. The other wiring is exercised only when `prepareSchema` and `./gradlew build` run in the modules that apply the conventions.
* Bad, because Gradle itself must run on the toolchain's JDK, which the plugin classes are compiled for. A Gradle daemon on an older JDK, including one an IDE starts, cannot load them.
* Bad, because every module that applies any convention gets the whole plugin build on its build-script classpath, including the Spring Boot, Flyway and jOOQ plugins.
* Bad, because another repository can reuse these plugins only by copying and adapting the build, as this one did. Shared distribution is a separate decision.

## More Information

* [Tests of the plugin build](../../tools/gradle/convention-plugins/src/test/groovy/buildlogic). ADR 0005 links the plugin scripts.
* [jOOQ Gradle plugin](https://github.com/etiennestuder/gradle-jooq-plugin).
