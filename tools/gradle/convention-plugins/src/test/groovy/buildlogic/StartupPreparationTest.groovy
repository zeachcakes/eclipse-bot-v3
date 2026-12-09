package buildlogic

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import java.nio.file.Files
import java.nio.file.Path

import static org.gradle.testkit.runner.TaskOutcome.FAILED
import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertNull
import static org.junit.jupiter.api.Assertions.assertTrue

class StartupPreparationTest {
    @TempDir
    Path projectDirectory

    @Test
    void startupPreparesOnlyItsSchemaBeforeVerificationAndCompilationEvenInParallel() {
        fixture()

        def result = runner(':server:bootRun', '--dry-run').build()
        List<String> orderedTasks = [
            ':schema:validateSchemaDatabase',
            ':schema:flywayMigrate',
            ':schema:verifySchemaTables',
            ':schema:generateJooq',
            ':schema:verifyGeneratedJooq',
            ':schema:compileJava',
            ':server:compileJava',
            ':server:bootRun',
        ]
        int previous = -1
        orderedTasks.each { String task ->
            int position = result.output.indexOf("${task} SKIPPED")
            assertTrue(position > previous, "Expected ${task} after the preceding stage:\n${result.output}")
            previous = position
        }
        assertFalse(result.output.contains(':unrelated:flywayMigrate'))
        assertFalse(result.output.contains(':unrelated:generateJooq'))
    }

    @Test
    void ordinaryBuildDoesNotScheduleMigrationsGenerationOrDatabaseChecks() {
        fixture()

        def result = runner(':server:build', '--dry-run').build()

        assertTrue(result.output.contains(':schema:verifyGeneratedJooq SKIPPED'))
        assertDatabaseTasksAbsent(result.output, 'schema')
    }

    @Test
    void startupFindsASchemaModuleThatIsConfiguredAfterTheServer() {
        fixture('app', 'zschema')

        def result = runner(':app:bootRun', '--dry-run').build()

        List<String> orderedTasks = [':zschema:flywayMigrate', ':zschema:verifySchemaTables',
            ':zschema:generateJooq', ':app:bootRun']
        int previous = -1
        orderedTasks.each { String task ->
            int position = result.output.indexOf("${task} SKIPPED")
            assertTrue(position > previous, "Expected ${task} after the preceding stage:\n${result.output}")
            previous = position
        }
    }

    @Test
    void serverWithoutASchemaDependencyStartsWithoutDatabaseTasks() {
        fixture()
        write('standalone/build.gradle', """
            plugins { id 'spring-boot-server-conventions' }
            dependencies { implementation project(':plain') }
            springBoot { mainClass = 'example.Application' }
        """)
        writeMainClass('standalone')
        projectDirectory.resolve('settings.gradle').toFile().append("include('standalone')\n")

        def result = runner(':standalone:bootRun', '--dry-run').build()

        assertTrue(result.output.contains(':standalone:bootRun SKIPPED'), result.output)
        assertDatabaseTasksAbsent(result.output, 'schema')
        assertDatabaseTasksAbsent(result.output, 'unrelated')
    }

    // Only the schema modules a server declares itself are its own. One that it reaches through
    // another project belongs to a different service and must not be prepared. A dry run keeps
    // the library's compilation from verifying that schema's missing generated sources.
    @Test
    void startupIgnoresASchemaModuleReachedOnlyThroughAnotherProject() {
        fixture()
        projectDirectory.resolve('plain/build.gradle').toFile().append("""
            dependencies { implementation project(':unrelated') }
        """)

        def result = runner(':server:bootRun', '--dry-run').build()

        assertTrue(result.output.contains(':schema:flywayMigrate SKIPPED'), result.output)
        assertTrue(result.output.contains(':unrelated:compileJava SKIPPED'), result.output)
        assertDatabaseTasksAbsent(result.output, 'unrelated')
    }

    @Test
    void eachServerSharingASchemaModulePreparesItWhenStartedAlone() {
        fixture('server', 'schema', ['second'])

        ['server', 'second'].each { String server ->
            def result = runner(":${server}:bootRun", '--dry-run').build()

            assertTrue(result.output.contains(":${server}:bootRun SKIPPED"), result.output)
            ['flywayMigrate', 'verifySchemaTables', 'generateJooq'].each { String task ->
                assertTrue(result.output.contains(":schema:${task} SKIPPED"), result.output)
            }
        }
    }

    // With configure-on-demand Gradle configures only the requested project and what it
    // explicitly asks for, so the schema module is not configured unless the convention asks.
    @Test
    void startupPreparesTheSchemaWithConfigureOnDemand() {
        fixture('app', 'zschema')

        def result = runner(':app:bootRun', '--dry-run', '--configure-on-demand').build()

        ['flywayMigrate', 'verifySchemaTables', 'generateJooq', 'prepareSchema'].each { String task ->
            assertTrue(result.output.contains(":zschema:${task} SKIPPED"), result.output)
        }
    }

    @Test
    void migrationFailurePreventsGenerationCompilationAndStartup() {
        fixture()
        simulatePreparationFailure('flywayMigrate')

        def result = runner(':server:bootRun').buildAndFail()

        assertEquals(FAILED, result.task(':schema:flywayMigrate').outcome)
        assertNull(result.task(':schema:generateJooq'))
        assertNull(result.task(':schema:compileJava'))
        assertNull(result.task(':server:bootRun'))
        assertTrue(result.output.contains('Simulated flywayMigrate failure'))
    }

    @Test
    void generationFailurePreventsVerificationCompilationAndStartup() {
        fixture()
        simulatePreparationFailure('generateJooq')

        def result = runner(':server:bootRun').buildAndFail()

        assertEquals(FAILED, result.task(':schema:generateJooq').outcome)
        assertNull(result.task(':schema:verifyGeneratedJooq'))
        assertNull(result.task(':schema:compileJava'))
        assertNull(result.task(':server:bootRun'))
        assertTrue(result.output.contains('Simulated generateJooq failure'), result.output)
    }

    // The server finds its schema module through its project dependency alone. The names
    // decide the order in which Gradle configures the projects, so tests can put the schema
    // module after the server.
    private void fixture(String server = 'server', String schema = 'schema', List<String> extraServers = []) {
        List<String> modules = [server, schema, 'unrelated', 'plain'] + extraServers
        write('settings.gradle', """
            pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
            dependencyResolutionManagement { repositories { mavenCentral() } }
            rootProject.name = 'startup-fixture'
            include(${modules.collect { "'${it}'" }.join(', ')})
        """)
        write('gradle.properties', 'baseJavaPackage=example\n')
        Files.createDirectories(projectDirectory.resolve('gradle'))
        Files.copy(Path.of(System.getProperty('test.versionCatalog')),
            projectDirectory.resolve('gradle/libs.versions.toml'))
        [schema, 'unrelated'].each { String module ->
            write("${module}/build.gradle", """
                plugins { id 'service-schema-conventions' }
                schemaDatabase {
                    schemaName = '${module}'
                    connectionKey = '${module}'
                    generatedPackage = 'example.${module}.jooq'
                    requiredTables = ['item']
                }
            """)
        }
        // A plain Java library: a project dependency without a schema prepares nothing.
        write('plain/build.gradle', """
            plugins { id 'java-core-conventions' }
        """)
        ([server] + extraServers).each { String module ->
            write("${module}/build.gradle", """
                plugins { id 'spring-boot-server-conventions' }
                dependencies {
                    implementation project(':plain')
                    implementation project(':${schema}')
                }
                springBoot { mainClass = 'example.Application' }
            """)
            writeMainClass(module)
        }
    }

    private void writeMainClass(String module) {
        write("${module}/src/main/java/example/Application.java", '''
            package example;
            public class Application { public static void main(String[] args) {} }
        ''')
    }

    private static void assertDatabaseTasksAbsent(String output, String schema) {
        ['validateSchemaDatabase', 'flywayMigrate', 'verifySchemaTables', 'generateJooq', 'prepareSchema'].each {
            assertFalse(output.contains(":${schema}:${it} SKIPPED"), output)
        }
    }

    // Replace external work only in the fixture. The actual plugin dependency graph still
    // decides whether a failed preparation stage can reach verification or service startup.
    private void simulatePreparationFailure(String failedTask) {
        projectDirectory.resolve('schema/build.gradle').toFile().append("""
            // The synthetic action does not execute jOOQ, so it needs no downloaded generator classpath.
            afterEvaluate { configurations.jooqGenerator.dependencies.clear() }
            ['validateSchemaDatabase', 'flywayMigrate', 'verifySchemaTables', 'generateJooq'].each { taskName ->
                tasks.named(taskName) {
                    actions.clear()
                    doLast {
                        if (name == '${failedTask}') {
                            throw new GradleException('Simulated ${failedTask} failure')
                        }
                    }
                }
            }
        """)
    }

    private GradleRunner runner(String... arguments) {
        GradleRunner.create()
            .withProjectDir(projectDirectory.toFile())
            .withPluginClasspath()
            .withArguments(arguments.toList() + ['--parallel', '--no-configuration-cache', '--stacktrace'])
    }

    private void write(String relativePath, String text) {
        Path path = projectDirectory.resolve(relativePath)
        Files.createDirectories(path.parent)
        Files.writeString(path, text.stripIndent())
    }
}
