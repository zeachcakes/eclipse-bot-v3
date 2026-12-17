---
status: accepted
date: 2026-09-27
decision-makers: Kanishk Gupta
---

# Convention plugins in an included build, and automatic subproject discovery

## Context and Problem Statement

Java modules share their build configuration through convention plugins ([ADR 0004](0004-gradle-version-catalog-and-convention-plugins.md)). Each Java module is a subproject of one Gradle build ([ADR 0002](0002-gradle-build-tool.md)). Where do the convention plugins live, how are they written, and how does the root build find its subprojects?

## Decision Outcome

### Plugin build

* Convention plugins live in a separate Gradle build at `tools/gradle`. Its root project is `build-logic`, and its only subproject is `convention-plugins`. The root `settings.gradle` adds it with `includeBuild('tools/gradle')` inside `pluginManagement {}`.
* Each plugin is a Groovy precompiled script at `convention-plugins/src/main/groovy/<plugin-id>.gradle`. The project's `build.gradle` applies `groovy-gradle-plugin`. Without it, Gradle compiles nothing there.
* Modules apply a plugin by ID in their `plugins {}` block, with no version.
* `tools/gradle/settings.gradle` imports the root version catalog with `from(files('../../gradle/libs.versions.toml'))`, because an included build does not inherit it. The root build gets the catalog automatically and does not import it again. The build script of `convention-plugins` can then use `libs.<alias>` for its own dependencies.
* The generated `libs` accessors do not exist inside precompiled plugins. The scripts read the catalog by name, with `extensions.getByType(VersionCatalogsExtension).named('libs')` and `findLibrary('<alias>')`. This reads the catalog of the project that applies the plugin.
* Gradle names an included build after its directory, not after its root project. From the root build, the tasks of the plugin build are `:gradle:convention-plugins:<task>`. To run the plugin build on its own, use `./gradlew -p tools/gradle :convention-plugins:<task>`.

Two other ways to write and place the plugins were rejected:

* Plugins in `buildSrc/`: any change under `buildSrc/` invalidates the whole build.
* Binary plugin classes: precompiled scripts use the same Groovy DSL as the module build files.

### Subproject discovery

The root `settings.gradle` discovers subprojects. Listing them by hand was rejected, because every new subproject would need its own `include` line.

Every directory below the root with a `build.gradle` is a subproject named after its path. For example, `services/api/build.gradle` becomes `:services:api`. The walk follows these rules:

* It skips hidden directories and `build`, `docs`, `gradle`, `node_modules` and `src`, which never hold a subproject.
* It skips any directory with its own `settings.gradle`, because that is a separate build, such as `tools/gradle`.
* It calls `listFiles()` in the settings script itself. Groovy's `File.traverse` lists directories inside the Groovy runtime, where the configuration cache does not see the reads, so Gradle would miss new subprojects.

### Consequences

* Good, because a change to a convention plugin rebuilds only the plugin build, not the whole build.
* Good, because a new subproject needs only a directory with a `build.gradle`.
* Bad, because the plugins look up catalog entries by string, so a wrong alias fails at configuration time, not at compile time.
* Bad, because the configuration cache tracks every directory that the walk lists. A new file in one of them, such as a new top-level file, forces one reconfigure. Skipping `src` keeps source edits from doing that.
* Bad, because the project name is the last path segment. `services/catalog/schema` and `services/guild/schema` are both projects named `schema`, with the same group and version, so their coordinates would clash if they were published.
* Bad, because the VS Code Gradle extension checks precompiled scripts against the wrong classpath and reports false "unable to resolve class" errors. `.vscode/settings.json` treats those scripts as plain Groovy to hide the errors, so they get no Gradle completion either.

## More Information

* Plugin build: [settings](../../tools/gradle/settings.gradle), [build script](../../tools/gradle/convention-plugins/build.gradle), and [plugin scripts and helpers](../../tools/gradle/convention-plugins/src/main/groovy).
* Gradle documentation: [composite builds](https://docs.gradle.org/current/userguide/composite_builds.html) and [precompiled script plugins](https://docs.gradle.org/current/userguide/implementing_gradle_plugins_precompiled.html).
