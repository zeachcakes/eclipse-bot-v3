---
status: accepted
date: 2026-10-20
decision-makers: Kanishk Gupta
---

# Per-service database schemas with explicit preparation

## Context and Problem Statement

Services keep their data in PostgreSQL ([ADR 0003](0003-postgresql-datastore.md)). Each service changes its tables with Flyway migrations and queries them through jOOQ classes generated from the migrated schema.

When do migrations run and sources get generated, so that an ordinary build never needs or changes a database? How are credentials supplied without leaking them?

## Considered Options

* Generate jOOQ sources during compilation, migrating the database as part of the build.
* Migrate at application startup with Spring Boot's Flyway integration.
* Run migration and generation only in explicit preparation tasks, and verify the generated sources in every build.

## Decision Outcome

Chosen option: "Run migration and generation only in explicit preparation tasks", because an ordinary build must never start, migrate or depend on a database, and a missing or stale generated model must fail clearly instead of compiling something incomplete.

* Generating during compilation needs a live database for every build and migrates a shared database as a side effect.
* Migrating at startup needs the migration role's rights in every running service. Services only get the application role.

### Schemas and roles

* Each Java service that stores data owns one PostgreSQL schema. Services can share a development database, but never a schema.
* Each schema has a migration role that owns it and a separate application role with only runtime grants. Create the schema and both roles outside Gradle. The schema and its migration role must exist before Flyway runs. Flyway never creates, cleans, repairs or baselines a schema.
* Migrations are schema-qualified SQL files in the schema module's `src/main/resources/db/migration`. An applied migration never changes; a change is a new versioned migration.
* Cross-service schema ownership or generation needs its own decision.

### Schema modules

A schema module applies `service-schema-conventions` ([ADR 0006](0006-layered-convention-plugins.md)) and configures it:

```groovy
schemaDatabase {
    schemaName = 'catalog'
    generatedPackage = 'com.clashofclans.eclipse.catalog.jooq'
    connectionKey = 'catalog'
    requiredTables = ['item']
}
```

All four settings are required and have no defaults. `generatedPackage` must be a Java package within `baseJavaPackage`. `requiredTables` is a nonempty list of table names without the schema name; [ADR 0011](0011-schema-preparation-before-development-startup.md) explains the check. The schema name, connection key and table names must match `[a-z][a-z0-9_]*`.

A server declares its dependency on its schema module itself. The schema plugin never changes the server.

### Database settings

The connection key selects the settings. For `catalog`:

| Setting | Environment variable | Gradle property |
| --- | --- | --- |
| JDBC URL | `CATALOG_DB_URL` | `catalog.db.url` |
| Migration role | `CATALOG_DB_USER` | `catalog.db.user` |
| Migration password | `CATALOG_DB_PASSWORD` | `catalog.db.password` |

* An environment variable that is present wins over its Gradle property, even when it is blank. A blank or invalid value is an error, not a fallback. The property, for example in `~/.gradle/gradle.properties`, is used only when the variable is absent.
* There are no global `DB_*` settings and no default endpoint. Settings are read only when a database task runs, so listing or configuring the build needs no credentials.
* The URL must be a PostgreSQL JDBC URL without credentials in it. The password is used exactly as given, including any spaces.
* Errors name the missing or invalid settings, never their values, and nothing prints a resolved setting.
* Local values come from the root `.env` ([ADR 0010](0010-centralized-development-workflow.md)). Never put secrets in tracked files or `-P` arguments.
* Gradle and jOOQ can write connection details into files under `build/`, so build directories stay ignored and are never shared.

### Tasks

| Task | What it does |
| --- | --- |
| `validateSchemaDatabase` | Checks the settings without connecting |
| `flywayInfo`, `flywayValidate` | Shows or validates this schema's migration history |
| `flywayMigrate` | Applies this schema's pending migrations |
| `verifySchemaTables` | Checks that the required tables exist |
| `generateJooq` | Generates the jOOQ sources from the migrated schema |
| `prepareSchema` | Runs the whole preparation |
| `verifyGeneratedJooq` | Checks the generated sources without a database |

An arrow means "depends on":

```text
prepareSchema -> generateJooq -> verifySchemaTables -> flywayMigrate -> validateSchemaDatabase
flywayInfo, flywayValidate -> validateSchemaDatabase
compileJava, check -> verifyGeneratedJooq
```

* `compileJava`, `test`, `check`, `jar`, `bootJar` and `build` never depend on migration or generation. A server's `bootRun` does: it prepares the schema first (ADR 0011).
* `verifyGeneratedJooq` runs after `generateJooq` when both are requested, so `prepareSchema build` works.
* Database tasks read credentials at run time and refuse to run with the configuration cache, which is otherwise on ([ADR 0004](0004-gradle-version-catalog-and-convention-plugins.md)). Run them with `--no-configuration-cache`.
* Migration and generation always run when asked and never come from the build cache, because Gradle cannot see changes in the database.

### Flyway

* Flyway reads only the module's migration directory, as an absolute `filesystem:` location. It works only in the service schema and keeps `flyway_schema_history` there.
* `createSchemas`, `outOfOrder` and `baselineOnMigrate` are off. `validateOnMigrate`, `validateMigrationNaming` and `cleanDisabled` are on.
* `flywayClean`, `flywayRepair`, `flywayBaseline` and `flywayUndo` always fail. That work needs a separate, deliberate procedure.
* Generic Flyway settings cannot redirect a task or relax this policy. The database tasks reject `FLYWAY_*` environment variables, `flyway.*` system and Gradle properties, Flyway config files and `flyway.conf` files.

### jOOQ

* The open-source edition of jOOQ generates records, immutable POJOs and fluent setters. It covers only the service schema, without `flyway_schema_history`, and writes to `build/generated-src/jooq/main`.
* A module can add generator settings, as the guild module does with a forced type and names for join paths. A new kind of setting must also be added to the fingerprint below, or a change to it goes unnoticed.
* Generated sources stay untracked. Error Prone and NullAway skip them; handwritten code keeps every check.

### Generated-source state

* `build/jooq/generation-state.json` holds a SHA-256 fingerprint of the generation inputs and SHA-256 hashes of the generated Java files.
* The fingerprint covers the schema, the generated package, the jOOQ and Flyway versions, the generator settings listed in `SchemaTaskSupport.generationConfiguration`, and the path and content of every migration. It holds no timestamps, absolute paths or credentials.
* Preparation deletes the old state file before it migrates, and clears only its own output before it generates. It writes the new file atomically, and only after everything succeeds, so a failure leaves no valid state file.
* `verifyGeneratedJooq` fails if the state file is missing or malformed, if the output is empty, or if an input or a generated file changed. The error names the `prepareSchema` task to run. The check never reads credentials.
* The state file proves that the sources match the last local preparation. It does not show whether the database changed after that. `flywayValidate` compares the migration history with the migration files, but it does not notice a table that someone deleted by hand (ADR 0011).

### Running service

* The service connects with the application role, never with the migration role. It reads `<SERVICE>_DB_URL`, `<SERVICE>_APP_DB_USER` and `<SERVICE>_APP_DB_PASSWORD`, for example `CATALOG_APP_DB_USER`, and sets its schema with `spring.datasource.hikari.schema`.
* Spring's Flyway integration and SQL initialization are off at startup.
* Unit tests never touch a database. [ADR 0015](0015-java-testing-and-code-quality.md) defines the test layers.
* [ADR 0014](0014-blocking-servers-on-virtual-threads.md) describes data access and transactions.

### Consequences

* Good, because libraries and services build and test without a database, and an ordinary build never changes one.
* Good, because each service keeps its own settings, migration history, generated sources and state, even when services share a database.
* Good, because missing or stale generated sources fail early, and the error names the task that fixes them.
* Bad, because a fresh checkout, a `clean` or a migration change needs database access and `prepareSchema` before consumers compile. Generated sources cannot come from git or the build cache.
* Bad, because database tasks need `--no-configuration-cache`.
* Bad, because the state file cannot detect drift in the live database.
* Open: production migration orchestration, deployment, secret managers, backups and authentication need their own decisions.

## More Information

The [development guide](../development.md) has the setup, preparation and startup commands, and [troubleshooting](../development.md#troubleshooting).

### Adding a service

For a service named `orders`:

1. Create `services/orders/schema` and `services/orders/server`, each with a `build.gradle` ([ADR 0005](0005-convention-plugins-included-build.md) covers discovery).
2. Apply `service-schema-conventions` in the schema module. Set `schemaName = 'orders'`, `connectionKey = 'orders'`, `generatedPackage = 'com.clashofclans.eclipse.orders.jooq'` and `requiredTables`.
3. Create the `orders` schema and its two roles, and add migrations for `orders` only.
4. Apply `spring-boot-server-conventions` in the server module, declare `implementation project(':services:orders:schema')`, and set its main class.
5. Supply `ORDERS_DB_*` for migration, and `ORDERS_APP_DB_USER` and `ORDERS_APP_DB_PASSWORD` for the running service, which connects through `ORDERS_DB_URL`. Set `spring.datasource.hikari.schema` to `orders`.
6. Run `./gradlew :services:orders:schema:prepareSchema --no-configuration-cache`, then build.

### References

* [Flyway Gradle task configuration](https://github.com/flyway/flyway/blob/main/flyway-plugins/flyway-gradle-plugin/src/main/java/org/flywaydb/gradle/task/AbstractFlywayTask.java)
* [jOOQ Gradle plugin task wiring](https://github.com/etiennestuder/gradle-jooq-plugin/blob/main/src/main/groovy/nu/studer/gradle/jooq/JooqPlugin.java)
