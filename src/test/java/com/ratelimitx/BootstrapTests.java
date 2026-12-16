package com.ratelimitx;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

class BootstrapTests extends IntegrationTest {
    private static final String PASSWORD = UUID.randomUUID().toString();

    @DynamicPropertySource
    static void enableBootstrap(DynamicPropertyRegistry properties) {
        properties.add("auth.bootstrap.enabled", () -> true);
        properties.add("auth.bootstrap.email", () -> " Admin@Example.org ");
        properties.add("auth.bootstrap.name", () -> "Initial Admin");
        properties.add("auth.bootstrap.password", () -> PASSWORD);
    }

    @Test
    void enabledBootstrapProvisionsBeforeServingRequests(@Autowired JdbcTemplate jdbc,
                                                         @Autowired PasswordEncoder passwords) {
        var hash = jdbc.queryForObject("""
                SELECT u.password_hash FROM users u JOIN plans p ON u.plan_id = p.id
                WHERE u.email = 'admin@example.org' AND u.role = 'ADMIN' AND p.name = 'FREE'
                """, String.class);
        assertThat(passwords.matches(PASSWORD, hash)).isTrue();
    }
}
