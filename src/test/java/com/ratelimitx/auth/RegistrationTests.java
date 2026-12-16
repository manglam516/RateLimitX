package com.ratelimitx.auth;

import com.ratelimitx.user.Registration;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RegistrationTests {
    @Test
    void trimsAndNormalizesEmailButLeavesPasswordIntact() {
        String password = " " + java.util.UUID.randomUUID() + " ";
        var request = new Registration(" Ada ", " I@EXAMPLE.ORG ", password);
        assertThat(request.email()).isEqualTo("i@example.org");
        assertThat(request.name()).isEqualTo("Ada");
        assertThat(request.password().equals(password)).isTrue();
    }

    @Test
    void countsCodePointsForMinimumAndUtf8BytesForMaximum() {
        assertThat(valid("😀".repeat(7))).isFalse();
        assertThat(valid("😀".repeat(18))).isTrue();
        assertThat(valid("😀".repeat(18) + "x")).isFalse();
    }

    private boolean valid(String password) {
        return new Registration("Ada", "ada@example.org", password).isPasswordValid();
    }
}
