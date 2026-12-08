package com.aryan.dakiya;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Base class for tests that need a real PostgreSQL and a real Kafka.
 *
 * <p>Why real ones (Testcontainers) instead of fakes: our safety depends on PostgreSQL
 * features such as FOR UPDATE SKIP LOCKED and ON CONFLICT, and on how Kafka really behaves.
 * A fake would happily pass tests that the real thing fails.
 *
 * <p>The containers start ONCE (static block) and are shared by every test class, because
 * starting Kafka takes several seconds. Testcontainers removes them when the JVM exits.
 */
@SpringBootTest
@ActiveProfiles({"api", "worker", "test"})
public abstract class IntegrationTestBase {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.12-alpine");
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

    static {
        POSTGRES.start();
        KAFKA.start();
    }

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }
}
