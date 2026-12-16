package com.ratelimitx;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@DirtiesContext
@SpringBootTest(properties = "auth.bootstrap.enabled=false", webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
abstract class IntegrationTest {

    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17.12")
            .withPassword(UUID.randomUUID().toString());

    @Container
    static final GenericContainer<?> redis = new GenericContainer<>("redis:8.12.2")
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void connections(DynamicPropertyRegistry properties) {
        byte[] random = new byte[64];
        new SecureRandom().nextBytes(random);
        String secret = Base64.getEncoder().encodeToString(random);
        properties.add("auth.jwt.secret", () -> secret);
        properties.add("auth.jwt.issuer", () -> "test-issuer");
        properties.add("auth.jwt.lifetime", () -> "30m");
        properties.add("spring.datasource.url", postgres::getJdbcUrl);
        properties.add("spring.datasource.username", postgres::getUsername);
        properties.add("spring.datasource.password", postgres::getPassword);
        properties.add("spring.data.redis.host", redis::getHost);
        properties.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @LocalServerPort
    int port;
}
