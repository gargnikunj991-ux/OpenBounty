package com.openbounty.containers;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Base Testcontainers harness provisioning ephemeral PostgreSQL 16 and Redis 7.2 containers.
 * Uses {@code disabledWithoutDocker = true} so environments without a Docker daemon skip cleanly
 * while CI pipelines and Docker-enabled workstations validate native PostgreSQL locking and Redis.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.datasource.driver-class-name=org.postgresql.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.PostgreSQLDialect",
        "spring.cache.type=redis",
        "openbounty.rate-limit.enabled=true",
        "openbounty.rate-limit.redis-enabled=true",
        "openbounty.rate-limit.auth-requests-per-minute=5",
        "management.health.redis.enabled=true"
})
public abstract class AbstractPostgresRedisContainerTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("postgres:16-alpine")
    )
            .withDatabaseName("openbounty_tc")
            .withUsername("openbounty")
            .withPassword("openbounty");

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>(
            DockerImageName.parse("redis:7.2-alpine")
    )
            .withExposedPorts(6379);
}
