package com.clashofclans.eclipse.catalog.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.jooq.autoconfigure.JooqAutoConfiguration;
import org.springframework.boot.jooq.autoconfigure.SpringTransactionProvider;
import org.springframework.boot.sql.init.AbstractScriptDatabaseInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

class JdbcConfigurationTest {
    @Test
    void bindsApplicationCredentialsToOneLazyPoolWithOneTransactionManagerAndNoStartupSql() {
        var dataSources = new ArrayList<HikariDataSource>();
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        DataSourceAutoConfiguration.class,
                        DataSourceTransactionManagerAutoConfiguration.class,
                        TransactionAutoConfiguration.class,
                        JooqAutoConfiguration.class,
                        DataSourceInitializationAutoConfiguration.class))
                .withUserConfiguration(JdbcItemRepository.class)
                .withInitializer(context -> {
                    try {
                        var sources = new YamlPropertySourceLoader().load(
                                "application", new ClassPathResource("application.yml"));
                        sources.forEach(context.getEnvironment().getPropertySources()::addLast);
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                })
                .withPropertyValues(
                        "CATALOG_DB_URL=jdbc:postgresql://127.0.0.1:1/unused_test_database",
                        "CATALOG_APP_DB_USER=catalog_application",
                        "CATALOG_APP_DB_PASSWORD=application-test-value",
                        "CATALOG_DB_USER=catalog_migration",
                        "CATALOG_DB_PASSWORD=migration-test-value")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(HikariDataSource.class);
                    assertThat(context).hasSingleBean(PlatformTransactionManager.class);
                    assertThat(context).hasSingleBean(DSLContext.class);
                    assertThat(context).hasSingleBean(JdbcItemRepository.class);

                    var dataSource = context.getBean(HikariDataSource.class);
                    dataSources.add(dataSource);
                    assertThat(dataSource.getJdbcUrl())
                            .isEqualTo("jdbc:postgresql://127.0.0.1:1/unused_test_database");
                    assertThat(dataSource.getUsername()).isEqualTo("catalog_application");
                    assertThat(dataSource.getPassword()).isEqualTo("application-test-value");
                    assertThat(dataSource.getSchema()).isEqualTo("catalog");
                    // Spring Boot's HikariDataSource stays lazy until its first getConnection().
                    assertThat(dataSource.getHikariPoolMXBean()).isNull();

                    var transactionManager = context.getBean(PlatformTransactionManager.class);
                    assertThat(transactionManager).isInstanceOfSatisfying(JdbcTransactionManager.class,
                            jdbc -> assertThat(jdbc.getDataSource()).isSameAs(dataSource));
                    var provider = context.getBean(DSLContext.class).configuration().transactionProvider();
                    assertThat(provider).isInstanceOf(SpringTransactionProvider.class)
                            .hasFieldOrPropertyWithValue("transactionManager", transactionManager);
                    // Without spring.jooq.sql-dialect, Boot opens a connection at startup to find the dialect.
                    assertThat(context.getBean(DSLContext.class).dialect()).isEqualTo(SQLDialect.POSTGRES);

                    assertThat(context.getEnvironment().getProperty("spring.threads.virtual.enabled"))
                            .isEqualTo("true");
                    assertThat(context.getEnvironment().getProperty("spring.flyway.enabled"))
                            .isEqualTo("false");
                    assertThat(context.getEnvironment().getProperty("spring.sql.init.mode"))
                            .isEqualTo("never");
                    assertThat(context).doesNotHaveBean(AbstractScriptDatabaseInitializer.class);
                });
        assertThat(dataSources).hasSize(1);
        assertThat(dataSources.getFirst().isClosed()).isTrue();
    }
}
