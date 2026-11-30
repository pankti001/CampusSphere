package com.campussphere.backend.config;

import java.sql.SQLException;

import org.flywaydb.core.api.MigrationVersion;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * Guards automatic Flyway migration at start-up:
 * - only the expected database is migrated (campus_sphere_test under the test profile, otherwise campus_sphere_dev;
 *   app.flyway.expected-database overrides the name, for example on another computer);
 * - a brand-new, empty database (no migration history) is built in full, so a fresh install works;
 * - an existing database never gets new migrations (V4 or later) automatically unless app.flyway.allow-v4-development
 *   is true: new migrations on a database with data are applied only after the owner's approval.
 */
@Configuration(proxyBeanMethods = false)
public class FlywayDatabaseGuard {
    @Bean
    FlywayMigrationStrategy guardedFlywayMigration(Environment environment,
            @Value("${app.flyway.allow-v4-development:false}") boolean allowV4Development) {
        boolean test = environment.acceptsProfiles(Profiles.of("test"));
        String configured = environment.getProperty("app.flyway.expected-database", "");
        String expectedDatabase = !configured.isBlank() ? configured.strip() : test ? "campus_sphere_test" : "campus_sphere_dev";

        return flyway -> {
            try (var connection = flyway.getConfiguration().getDataSource().getConnection();
                 var statement = connection.prepareStatement("SELECT current_database()");
                 var result = statement.executeQuery()) {
                if (!result.next() || !expectedDatabase.equals(result.getString(1))) {
                    throw new IllegalStateException(
                            "Flyway migration refused: expected database " + expectedDatabase);
                }
            } catch (SQLException e) {
                throw new IllegalStateException(
                        "Could not verify the Flyway database before migration", e);
            }

            var applied = flyway.info().applied();
            boolean freshInstall = applied != null && applied.length == 0;
            if (!test && !allowV4Development && !freshInstall) {
                var version = MigrationVersion.fromVersion("4");
                for (var migration : flyway.info().pending()) {
                    if (migration.getVersion() != null && migration.getVersion().compareTo(version) >= 0) {
                        throw new IllegalStateException(
                                "Flyway migration refused: V4 development rollout has not been approved");
                    }
                }
            }
            flyway.migrate();
        };
    }
}
