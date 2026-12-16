package com.ratelimitx.user;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

import jakarta.validation.constraints.*;

public record Registration(
        @NotBlank @Pattern(regexp = "[^\\p{Cntrl}]+") @Size(max = 100) String name,
        @NotBlank @Email @Size(max = 254) String email,
        @NotBlank @Size(max = 72) String password) {

    public Registration {
        name = name == null ? null : name.strip();
        email = normalize(email);
    }

    public static String normalize(String email) {
        return email == null ? null : email.strip().toLowerCase(Locale.ROOT);
    }

    @AssertTrue
    public boolean isPasswordValid() {
        return password != null && password.codePointCount(0, password.length()) >= 8
                && fitsBcrypt(password);
    }

    public static boolean fitsBcrypt(String value) {
        return value != null && value.getBytes(StandardCharsets.UTF_8).length <= 72
                && StandardCharsets.UTF_8.newEncoder().canEncode(value);
    }

    @Override
    public String toString() {
        return "Registration[redacted]";
    }
}
