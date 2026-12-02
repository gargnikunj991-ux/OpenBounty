package com.openbounty.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@DisplayName("Flyway Versioned Schema Migration Tests")
class FlywayMigrationTest {

    @Autowired
    private Flyway flyway;

    @Test
    @DisplayName("All Flyway migrations (V1..V5) are applied and validated without pending scripts")
    void testAllMigrationsApplied() {
        MigrationInfo[] applied = flyway.info().applied();
        MigrationInfo[] pending = flyway.info().pending();

        assertThat(applied).hasSizeGreaterThanOrEqualTo(5);
        assertThat(pending).isEmpty();
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("5");
    }
}
